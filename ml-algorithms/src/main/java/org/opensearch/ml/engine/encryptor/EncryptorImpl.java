/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.encryptor;

import static org.opensearch.ml.common.CommonValue.MASTER_KEY;
import static org.opensearch.ml.common.CommonValue.ML_CONFIG_INDEX;
import static org.opensearch.ml.common.CommonValue.TENANT_ID_FIELD;
import static org.opensearch.ml.common.MLConfig.CREATE_TIME_FIELD;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MASTER_KEY_CACHE_TTL_MINUTES;
import static org.opensearch.ml.common.utils.StringUtils.hashString;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.spec.SecretKeySpec;

import org.opensearch.OpenSearchException;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.ResourceNotFoundException;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.support.ContextPreservingActionListener;
import org.opensearch.cluster.ClusterChangedEvent;
import org.opensearch.cluster.ClusterState;
import org.opensearch.cluster.ClusterStateListener;
import org.opensearch.cluster.metadata.IndexMetadata;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.Strings;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.engine.VersionConflictEngineException;
import org.opensearch.ml.common.PluginSdkClient;
import org.opensearch.ml.common.exception.MLException;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.GetDataObjectResponse;
import org.opensearch.remote.metadata.client.PutDataObjectRequest;
import org.opensearch.remote.metadata.client.PutDataObjectResponse;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.search.fetch.subphase.FetchSourceContext;
import org.opensearch.transport.client.Client;

import com.amazonaws.encryptionsdk.AwsCrypto;
import com.amazonaws.encryptionsdk.CommitmentPolicy;
import com.amazonaws.encryptionsdk.CryptoResult;
import com.amazonaws.encryptionsdk.jce.JceMasterKey;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.RemovalListener;
import com.google.common.cache.RemovalNotification;

import lombok.extern.log4j.Log4j2;

@Log4j2
public class EncryptorImpl implements Encryptor, ClusterStateListener {

    public static final String MASTER_KEY_NOT_READY_ERROR =
        "The ML encryption master key has not been initialized yet. Please retry after waiting for 10 seconds.";
    private ClusterService clusterService;
    private Client client;
    private SdkClient sdkClient;
    private final Map<String, List<ActionListener<Boolean>>> tenantWaitingListenerMap = new ConcurrentHashMap<>();
    private final Cache<String, String> tenantMasterKeys;
    private MLIndicesHandler mlIndicesHandler;
    private final Object lock = new Object();
    private volatile long masterKeyCacheTtlMinutes;
    // Bumped whenever the ML config index is replaced (see clusterChanged), which clears every cached master key.
    private final AtomicLong keyGeneration = new AtomicLong();
    // Per tenant, the key generation at which the in-flight master key fetch started. A fetch that completes after
    // the index was replaced read the old index, so its key is not cached.
    private final Map<String, Long> fetchGenerations = new ConcurrentHashMap<>();
    // Makes "check the fetch's generation, then cache its key" atomic with "bump the generation, then clear the cache",
    // so a fetch that passed the check cannot cache an old key after clusterChanged has cleared the cache.
    private final Object keyCacheLock = new Object();

    // concurrent map can't have null as a key. This is to support single tenancy
    // assigning some random string so that it can't be duplicate
    public static final String DEFAULT_TENANT_ID = "03000200-0400-0500-0006-000700080009";

    /**
     * Creates the encryptor that keeps its master keys in the ML config index.
     *
     * @param clusterService the cluster service
     * @param client the node client, whose thread context each request that waits for a master key continues in
     * @param pluginSdkClient the SdkClient that reads and writes the ML config index as the plugin subject
     * @param mlIndicesHandler creates the ML config index
     */
    public EncryptorImpl(ClusterService clusterService, Client client, PluginSdkClient pluginSdkClient, MLIndicesHandler mlIndicesHandler) {
        this.masterKeyCacheTtlMinutes = ML_COMMONS_MASTER_KEY_CACHE_TTL_MINUTES.get(clusterService.getSettings());
        this.tenantMasterKeys = CacheBuilder
            .newBuilder()
            .expireAfterWrite(masterKeyCacheTtlMinutes, TimeUnit.MINUTES)
            .removalListener(new RemovalListener<String, String>() {
                @Override
                public void onRemoval(RemovalNotification<String, String> notification) {
                    log.info("Master key cache entry removed - Tenant: {}, Cause: {}", notification.getKey(), notification.getCause());
                }
            })
            .build();
        this.clusterService = clusterService;
        this.client = client;
        this.sdkClient = pluginSdkClient.get();
        this.mlIndicesHandler = mlIndicesHandler;
    }

    // Package-private constructor for testing with custom TTL
    @VisibleForTesting
    EncryptorImpl(
        ClusterService clusterService,
        Client client,
        PluginSdkClient pluginSdkClient,
        MLIndicesHandler mlIndicesHandler,
        long cacheTtl,
        TimeUnit timeUnit
    ) {
        this.tenantMasterKeys = CacheBuilder
            .newBuilder()
            .expireAfterWrite(cacheTtl, timeUnit)
            .removalListener(new RemovalListener<String, String>() {
                @Override
                public void onRemoval(RemovalNotification<String, String> notification) {
                    log.info("Master key cache entry removed - Tenant: {}, Cause: {}", notification.getKey(), notification.getCause());
                }
            })
            .build();
        this.clusterService = clusterService;
        this.client = client;
        this.sdkClient = pluginSdkClient.get();
        this.mlIndicesHandler = mlIndicesHandler;
    }

    public EncryptorImpl(String tenantId, String masterKey) {
        this(tenantId, masterKey, 5, TimeUnit.MINUTES);  // Default 5 minutes for testing
    }

    // Package-private constructor for testing with custom TTL
    EncryptorImpl(String tenantId, String masterKey, long cacheTtl, TimeUnit timeUnit) {
        this.tenantMasterKeys = CacheBuilder
            .newBuilder()
            .expireAfterWrite(cacheTtl, timeUnit)
            .removalListener(new RemovalListener<String, String>() {
                @Override
                public void onRemoval(RemovalNotification<String, String> notification) {
                    log.info("Master key cache entry removed - Tenant: {}, Cause: {}", notification.getKey(), notification.getCause());
                }
            })
            .build();
        this.tenantMasterKeys.put(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID), masterKey);
    }

    /**
     * Clears every cached master key when the ML config index that holds them is replaced: deleted, recreated, or
     * restored from a snapshot. Deleting or recreating the index changes its index UUID; restoring a snapshot over the
     * existing (closed) index keeps the index UUID but sets a new history UUID, so both are compared. The cache would
     * otherwise keep serving the key of the old index, so this node would fail to decrypt credentials encrypted with
     * the new key and would encrypt new credentials with a key no other node has. The next encrypt or decrypt reads
     * the key again.
     */
    @Override
    public void clusterChanged(ClusterChangedEvent event) {
        if (!event.metadataChanged()) {
            return;
        }
        String previousIdentity = configIndexIdentity(event.previousState());
        String currentIdentity = configIndexIdentity(event.state());
        // Creating the index (none -> new) replaces nothing: the cache was cleared when an earlier index was deleted.
        // A request can see the new index and fetch its key before this node's listeners run, so clearing here would
        // discard a valid key.
        if (previousIdentity == null || previousIdentity.equals(currentIdentity)) {
            return;
        }
        synchronized (keyCacheLock) {
            keyGeneration.incrementAndGet();
            tenantMasterKeys.invalidateAll();
        }
        log.info("ML config index changed ({} -> {}), cleared cached master keys", previousIdentity, currentIdentity);
    }

    /** The config index's UUID and history UUID, or null if the index does not exist. */
    private static String configIndexIdentity(ClusterState state) {
        IndexMetadata indexMetadata = state.metadata().index(ML_CONFIG_INDEX);
        if (indexMetadata == null) {
            return null;
        }
        return indexMetadata.getIndexUUID() + "/" + indexMetadata.getSettings().get(IndexMetadata.SETTING_HISTORY_UUID);
    }

    @Override
    public void setMasterKey(String tenantId, String masterKey) {
        this.tenantMasterKeys.put(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID), masterKey);
    }

    @Override
    public String getMasterKey(String tenantId) {
        return tenantMasterKeys.getIfPresent(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID));
    }

    @Override
    public void encrypt(List<String> plainTexts, String tenantId, ActionListener<List<String>> listener) {
        ActionListener<Boolean> initListener = ActionListener.wrap(result -> {
            encryptTexts(plainTexts, tenantMasterKeys.getIfPresent(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID)), listener);
        }, listener::onFailure);
        String masterKey = getOrInitMasterKey(tenantId, initListener);
        if (masterKey != null) {
            encryptTexts(plainTexts, masterKey, listener);
        }
    }

    private void encryptTexts(List<String> plainTexts, String masterKey, ActionListener<List<String>> listener) {
        final AwsCrypto crypto = AwsCrypto.builder().withCommitmentPolicy(CommitmentPolicy.RequireEncryptRequireDecrypt).build();
        JceMasterKey jceMasterKey = createJceMasterKey(masterKey);
        List<String> encryptedResults = new ArrayList<>();
        for (String plainText : plainTexts) {
            final CryptoResult<byte[], JceMasterKey> encryptResult = crypto
                .encryptData(jceMasterKey, plainText.getBytes(StandardCharsets.UTF_8));
            encryptedResults.add(Base64.getEncoder().encodeToString(encryptResult.getResult()));
        }
        listener.onResponse(encryptedResults);
    }

    @Override
    public void decrypt(List<String> encryptedTexts, String tenantId, ActionListener<List<String>> listener) {
        ActionListener<Boolean> initListener = ActionListener.wrap(result -> {
            decryptTexts(encryptedTexts, tenantMasterKeys.getIfPresent(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID)), listener);
        }, listener::onFailure);
        String masterKey = getOrInitMasterKey(tenantId, initListener);
        if (masterKey != null) {
            decryptTexts(encryptedTexts, masterKey, listener);
        }
    }

    private void decryptTexts(List<String> encryptedTexts, String masterKey, ActionListener<List<String>> listener) {
        final AwsCrypto crypto = AwsCrypto.builder().withCommitmentPolicy(CommitmentPolicy.RequireEncryptRequireDecrypt).build();
        JceMasterKey jceMasterKey = createJceMasterKey(masterKey);
        List<String> decryptedTextList = new ArrayList<>();
        for (String encryptedText : encryptedTexts) {
            final CryptoResult<byte[], JceMasterKey> decryptedResult = crypto
                .decryptData(jceMasterKey, Base64.getDecoder().decode(encryptedText));
            decryptedTextList.add(new String(decryptedResult.getResult()));
        }
        listener.onResponse(decryptedTextList);
    }

    @Override
    public String generateMasterKey() {
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        return Base64.getEncoder().encodeToString(keyBytes);
    }

    private JceMasterKey createJceMasterKey(String masterKey) {
        if (masterKey == null) {
            // The key was cached for a waiting request, then cleared by clusterChanged before the request read it.
            throw new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR);
        }
        byte[] bytes = Base64.getDecoder().decode(masterKey);
        return JceMasterKey.getInstance(new SecretKeySpec(bytes, "AES"), "Custom", "", "AES/GCM/NOPADDING");
    }

    private String getOrInitMasterKey(String tenantId, ActionListener<Boolean> listener) {
        String effectiveTenantId = Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID);
        String masterKey = tenantMasterKeys.getIfPresent(effectiveTenantId);
        if (masterKey != null) {
            return masterKey;
        }

        List<ActionListener<Boolean>> waitingListeners = tenantWaitingListenerMap
            .computeIfAbsent(effectiveTenantId, k -> new CopyOnWriteArrayList<>());
        synchronized (waitingListeners) {
            masterKey = tenantMasterKeys.getIfPresent(effectiveTenantId);
            if (masterKey != null) {
                log.debug("Master key generation is handled by other thread for tenant {}", tenantId);
                return masterKey;
            }
            boolean isFirstThread = waitingListeners.isEmpty();
            // The fetch completes in the context of the request that started it, so each request continues in its own.
            waitingListeners.add(ContextPreservingActionListener.wrapPreservingContext(listener, client.threadPool().getThreadContext()));
            if (!isFirstThread) {
                log
                    .debug(
                        "Master key generation for tenant {} already initiated by another thread - request queued until completion",
                        tenantId
                    );
                return null;
            }
        }

        log.info("Generating master key for tenant : {}", tenantId);
        String masterKeyId = MASTER_KEY;
        if (tenantId != null) {
            masterKeyId = MASTER_KEY + "_" + hashString(tenantId);
        }
        mlIndicesHandler.initMLConfigIndex(createInitMLConfigIndexListener(tenantId, masterKeyId));
        return null;
    }

    private void handleSuccess(String tenantId, String masterKey) {
        Long fetchGeneration = fetchGenerations.remove(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID));
        boolean stale;
        synchronized (keyCacheLock) {
            stale = fetchGeneration != null && fetchGeneration != keyGeneration.get();
            if (!stale) {
                this.tenantMasterKeys.put(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID), masterKey);
            }
        }
        if (stale) {
            // Outside the lock: this notifies the waiting requests.
            log.info("ML config index was replaced while the master key for tenant {} was being fetched, discarding it", tenantId);
            handleError(tenantId, null);
            return;
        }
        List<ActionListener<Boolean>> waitingListeners = tenantWaitingListenerMap
            .remove(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID));
        if (waitingListeners != null) {
            log
                .info(
                    "ML encryption master key initialized for tenant {}, responding to {} queued requests",
                    tenantId,
                    waitingListeners.size()
                );
            synchronized (waitingListeners) {
                waitingListeners.forEach(listener -> listener.onResponse(true));
                waitingListeners.clear();
            }
        }
    }

    private void handleError(String tenantId, Exception exception) {
        fetchGenerations.remove(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID));
        List<ActionListener<Boolean>> waitingListeners = tenantWaitingListenerMap
            .remove(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID));
        if (waitingListeners != null) {
            synchronized (waitingListeners) {
                if (exception != null) {
                    log.error("Failed to init master key for tenant {}", tenantId, exception);
                    if (exception instanceof RuntimeException) {
                        waitingListeners.forEach(listener -> listener.onFailure(exception));
                    } else {
                        waitingListeners.forEach(listener -> listener.onFailure(new MLException(exception)));
                    }
                } else {
                    waitingListeners.forEach(listener -> listener.onFailure(new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR)));
                }
                waitingListeners.clear();
            }
        }
    }

    private ActionListener<Boolean> createInitMLConfigIndexListener(
        String tenantId,
        String masterKeyId

    ) {
        return ActionListener
            .wrap(
                r -> handleInitMLConfigIndexSuccess(tenantId, masterKeyId),
                e -> handleInitMLConfigIndexFailure(tenantId, masterKeyId, e)
            );
    }

    private void handleInitMLConfigIndexSuccess(String tenantId, String masterKeyId) {
        // Taken once the config index exists, so creating it for the first time does not count as a replacement.
        fetchGenerations.put(Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID), keyGeneration.get());
        FetchSourceContext fetchSourceContext = new FetchSourceContext(true, Strings.EMPTY_ARRAY, Strings.EMPTY_ARRAY);
        GetDataObjectRequest getDataObjectRequest = createGetDataObjectRequest(tenantId, fetchSourceContext);

        sdkClient
            .getDataObjectAsync(getDataObjectRequest)
            .whenComplete((response, throwable) -> handleGetDataObjectResponse(tenantId, masterKeyId, response, throwable));
    }

    private void handleInitMLConfigIndexFailure(String tenantId, String masterKeyId, Exception e) {
        log.debug("Failed to init ML config index", e);
        handleError(tenantId, new RuntimeException("No response to create ML Config index", e));
    }

    private void handleGetDataObjectResponse(String tenantId, String masterKeyId, GetDataObjectResponse response, Throwable throwable) {
        log.debug("Completed Get MASTER_KEY Request, for tenant id:{}", tenantId);

        if (throwable != null) {
            handleGetDataObjectFailure(tenantId, throwable);
        } else {
            handleGetDataObjectSuccess(response, tenantId, masterKeyId);
        }
    }

    private void handleGetDataObjectFailure(String tenantId, Throwable throwable) {
        Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable, OpenSearchStatusException.class);
        log.debug("Failed to get ML encryption master key from config index", cause);
        handleError(tenantId, cause);
    }

    private void handleGetDataObjectSuccess(GetDataObjectResponse response, String tenantId, String masterKeyId) {
        try {
            GetResponse getMasterKeyResponse = response.parser() == null ? null : GetResponse.fromXContent(response.parser());
            if (getMasterKeyResponse != null && getMasterKeyResponse.isExists()) {
                Map<String, Object> source = getMasterKeyResponse.getSourceAsMap();
                if (source != null) {
                    Object keyValue = source.get(MASTER_KEY);
                    if (keyValue instanceof String) {
                        handleSuccess(tenantId, (String) keyValue);
                    } else {
                        log.error("Master key not found or not a string for tenantId: {}, masterKeyId: {}", tenantId, masterKeyId);
                        handleError(tenantId, new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR));
                    }
                } else {
                    log.error("Master key not found or not a string for tenantId: {}, masterKeyId: {}", tenantId, masterKeyId);
                    handleError(tenantId, new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR));
                }
            } else {
                initializeNewMasterKey(tenantId, masterKeyId);
            }
        } catch (Exception e) {
            log.debug("Failed to get ML encryption master key from config index", e);
            handleError(tenantId, e);
        }
    }

    private void initializeNewMasterKey(String tenantId, String masterKeyId) {
        final String generatedMasterKey = generateMasterKey();
        sdkClient
            .putDataObjectAsync(createPutDataObjectRequest(tenantId, masterKeyId, generatedMasterKey))
            .whenComplete((putDataObjectResponse, throwable1) -> {
                try {
                    handlePutDataObjectResponse(tenantId, masterKeyId, putDataObjectResponse, throwable1, generatedMasterKey);
                } catch (IOException e) {
                    log.debug("Failed to index ML encryption master key to config index", e);
                    handleError(tenantId, e);
                }
            });
    }

    private PutDataObjectRequest createPutDataObjectRequest(String tenantId, String masterKeyId, String generatedMasterKey) {
        return PutDataObjectRequest
            .builder()
            .tenantId(tenantId)
            .index(ML_CONFIG_INDEX)
            .id(masterKeyId)
            .overwriteIfExists(false)
            .dataObject(
                Map
                    .of(
                        MASTER_KEY,
                        generatedMasterKey,
                        CREATE_TIME_FIELD,
                        Instant.now().toEpochMilli(),
                        TENANT_ID_FIELD,
                        Objects.requireNonNullElse(tenantId, DEFAULT_TENANT_ID)
                    )
            )
            .build();
    }

    private void handlePutDataObjectResponse(
        String tenantId,
        String masterKeyId,
        PutDataObjectResponse putDataObjectResponse,
        Throwable throwable,
        String generatedMasterKey
    ) throws IOException {
        if (throwable != null) {
            handlePutDataObjectFailure(tenantId, masterKeyId, throwable);
        } else {
            IndexResponse indexResponse = IndexResponse.fromXContent(putDataObjectResponse.parser());
            log.info("Master key creation result: {}, Master key id: {}", indexResponse.getResult(), indexResponse.getId());
            handleSuccess(tenantId, generatedMasterKey);
        }
    }

    private void handlePutDataObjectFailure(String tenantId, String masterKeyId, Throwable throwable) {
        Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable, OpenSearchStatusException.class);
        if (cause instanceof VersionConflictEngineException
            || (cause instanceof OpenSearchException && ((OpenSearchException) cause).status() == RestStatus.CONFLICT)) {
            handleVersionConflict(tenantId, masterKeyId);
        } else {
            log.debug("Failed to index ML encryption master key to config index", cause);
            handleError(tenantId, cause);
        }
    }

    private void handleVersionConflict(String tenantId, String masterKeyId) {
        sdkClient
            .getDataObjectAsync(
                createGetDataObjectRequest(tenantId, new FetchSourceContext(true, Strings.EMPTY_ARRAY, Strings.EMPTY_ARRAY))
            )
            .whenComplete((response, throwable) -> {
                try {
                    handleVersionConflictResponse(tenantId, masterKeyId, response, throwable);
                } catch (IOException e) {
                    log.debug("Failed to get ML encryption master key from config index", e);
                    handleError(tenantId, e);
                }
            });
    }

    private GetDataObjectRequest createGetDataObjectRequest(String tenantId, FetchSourceContext fetchSourceContext) {
        String masterKeyId = MASTER_KEY;
        if (tenantId != null) {
            masterKeyId = MASTER_KEY + "_" + hashString(tenantId);
        }
        return GetDataObjectRequest
            .builder()
            .index(ML_CONFIG_INDEX)
            .id(masterKeyId)
            .tenantId(tenantId)
            .fetchSourceContext(fetchSourceContext)
            .build();
    }

    private void handleVersionConflictResponse(String tenantId, String masterKeyId, GetDataObjectResponse response1, Throwable throwable2)
        throws IOException {
        log.debug("Completed Get config item");

        if (throwable2 != null) {
            Exception cause1 = SdkClientUtils.unwrapAndConvertToException(throwable2, OpenSearchStatusException.class);
            log.debug("Failed to get ML encryption master key from config index", cause1);
            handleError(tenantId, new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR));
        } else {
            GetResponse getMasterKeyResponse = response1.parser() == null ? null : GetResponse.fromXContent(response1.parser());
            if (getMasterKeyResponse != null && getMasterKeyResponse.isExists()) {
                Map<String, Object> source = getMasterKeyResponse.getSourceAsMap();
                if (source != null) {
                    Object keyValue = source.get(MASTER_KEY);
                    if (keyValue instanceof String) {
                        handleSuccess(tenantId, (String) keyValue);
                    } else {
                        log.error("Master key not found or not a string for tenantId: {}, masterKeyId: {}", tenantId, masterKeyId);
                        handleError(tenantId, new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR));
                    }
                } else {
                    log.error("Master key not found or not a string for tenantId: {}, masterKeyId: {}", tenantId, masterKeyId);
                    handleError(tenantId, new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR));
                }
            } else {
                handleError(tenantId, new ResourceNotFoundException(MASTER_KEY_NOT_READY_ERROR));
            }
        }
    }
}

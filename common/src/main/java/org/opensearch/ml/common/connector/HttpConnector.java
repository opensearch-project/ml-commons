/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.connector;

import static org.opensearch.core.xcontent.XContentParserUtils.ensureExpectedToken;
import static org.opensearch.ml.common.CommonValue.BACKEND_ROLES_FIELD;
import static org.opensearch.ml.common.CommonValue.PROVISIONED_BY_FIELD;
import static org.opensearch.ml.common.CommonValue.TENANT_ID_FIELD;
import static org.opensearch.ml.common.CommonValue.VERSION_2_19_0;
import static org.opensearch.ml.common.CommonValue.VERSION_3_11_0;
import static org.opensearch.ml.common.CommonValue.VERSION_3_7_0;
import static org.opensearch.ml.common.CommonValue.VERSION_3_9_0;
import static org.opensearch.ml.common.connector.ConnectorProtocols.HTTP;
import static org.opensearch.ml.common.connector.ConnectorProtocols.validateProtocol;
import static org.opensearch.ml.common.utils.StringUtils.getParameterMap;
import static org.opensearch.ml.common.utils.StringUtils.isJson;
import static org.opensearch.ml.common.utils.StringUtils.isJsonOrNdjson;
import static org.opensearch.ml.common.utils.StringUtils.parseParameters;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.apache.commons.text.StringSubstitutor;
import org.opensearch.Version;
import org.opensearch.common.io.stream.BytesStreamOutput;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.common.io.stream.StreamInput;
import org.opensearch.core.common.io.stream.StreamOutput;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.connector.auth.OAuth2AuthConfig;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorInput;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.log4j.Log4j2;

@Log4j2
@NoArgsConstructor
@EqualsAndHashCode
@org.opensearch.ml.common.annotation.Connector(HTTP)
public class HttpConnector extends AbstractConnector {
    public static final String CREDENTIAL_FIELD = "credential";
    public static final String RESPONSE_FILTER_FIELD = "response_filter";
    public static final String PARAMETERS_FIELD = "parameters";
    public static final String SERVICE_NAME_FIELD = "service_name";
    public static final String REGION_FIELD = "region";
    // TODO: move the AgentUtils class from algorithm module to common module
    public static final String LLM_INTERFACE_OPENAI_V1_CHAT_COMPLETIONS = "openai/v1/chat/completions";
    /**
     * The oldest node version that carries {@code auth_config} on the transport and in its stored documents. A write
     * that carries one is refused while any node of the cluster is older. A fixed release, not {@code Version.CURRENT}.
     */
    public static final Version MINIMAL_SUPPORTED_VERSION_FOR_CONNECTOR_AUTH = VERSION_3_11_0;
    /**
     * The oldest node version that reads the {@code jwt} block with an optional {@code issuer} and the {@code header}
     * map; kept apart from {@link #MINIMAL_SUPPORTED_VERSION_FOR_CONNECTOR_AUTH} so that it can move on its own.
     */
    public static final Version MINIMAL_SUPPORTED_VERSION_FOR_PRIVATE_KEY_JWT = VERSION_3_11_0;

    // Allowlist of top-level JSON fields that _<field>_json / _<field>_additions_json parameters may inject.
    // Restricts injection to structured-output fields only; prevents callers from overriding
    // provider control fields such as "model", "stream", or "max_tokens".
    // Each entry corresponds to a FACTS_EXTRACTION_* constant in MemoryContainerConstants.
    // Any new field added here must have a matching constant wired into MemoryContainerHelper.schemaForUrl.
    static final Set<String> STRUCTURED_OUTPUT_ALLOWED_FIELDS = Set
        .of(
            "response_format",  // OpenAI, Azure OpenAI, DeepSeek, Ollama, Cohere
            "generationConfig", // Google Gemini
            "toolConfig"        // Amazon Bedrock Converse
        );

    // TODO: add RequestConfig like request time out,

    @Getter
    private OAuth2AuthConfig authConfig;

    @Builder
    public HttpConnector(
        String name,
        String description,
        String version,
        String protocol,
        Map<String, String> parameters,
        Map<String, String> credential,
        List<ConnectorAction> actions,
        List<String> backendRoles,
        AccessMode accessMode,
        User owner,
        ConnectorClientConfig connectorClientConfig,
        String tenantId,
        String provisionedBy,
        OAuth2AuthConfig authConfig
    ) {
        validateProtocol(protocol);
        if (actions != null) {
            for (ConnectorAction action : actions) {
                action.validatePrePostProcessFunctions(parameters);
            }
        }
        this.name = name;
        this.description = description;
        this.version = version;
        this.protocol = protocol;
        this.parameters = parameters;
        this.credential = credential;
        this.actions = actions;
        this.backendRoles = backendRoles;
        this.access = accessMode;
        this.owner = owner;
        this.connectorClientConfig = connectorClientConfig;
        this.tenantId = tenantId;
        this.provisionedBy = provisionedBy;
        this.authConfig = authConfig;
    }

    public HttpConnector(String protocol, XContentParser parser) throws IOException {
        this.protocol = protocol;

        ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.currentToken(), parser);
        while (parser.nextToken() != XContentParser.Token.END_OBJECT) {
            String fieldName = parser.currentName();
            parser.nextToken();

            switch (fieldName) {
                case NAME_FIELD:
                    name = parser.text();
                    break;
                case VERSION_FIELD:
                    version = parser.text();
                    break;
                case DESCRIPTION_FIELD:
                    description = parser.text();
                    break;
                case PROTOCOL_FIELD:
                    this.protocol = parser.text();
                    break;
                case PARAMETERS_FIELD:
                    Map<String, Object> map = parser.map();
                    parameters = getParameterMap(map);
                    break;
                case CREDENTIAL_FIELD:
                    credential = new HashMap<>();
                    credential.putAll(parser.mapStrings());
                    break;
                case ACTIONS_FIELD:
                    actions = new ArrayList<>();
                    ensureExpectedToken(XContentParser.Token.START_ARRAY, parser.currentToken(), parser);
                    while (parser.nextToken() != XContentParser.Token.END_ARRAY) {
                        actions.add(ConnectorAction.parse(parser));
                    }
                    break;
                case BACKEND_ROLES_FIELD:
                    ensureExpectedToken(XContentParser.Token.START_ARRAY, parser.currentToken(), parser);
                    backendRoles = new ArrayList<>();
                    while (parser.nextToken() != XContentParser.Token.END_ARRAY) {
                        backendRoles.add(parser.text());
                    }
                    break;
                case OWNER_FIELD:
                    owner = User.parse(parser);
                    break;
                case ACCESS_FIELD:
                    access = AccessMode.from(parser.text());
                    break;
                case CREATED_TIME_FIELD:
                    createdTime = Instant.ofEpochMilli(parser.longValue());
                    break;
                case LAST_UPDATED_TIME_FIELD:
                    lastUpdateTime = Instant.ofEpochMilli(parser.longValue());
                    break;
                case CLIENT_CONFIG_FIELD:
                    connectorClientConfig = ConnectorClientConfig.parse(parser);
                    break;
                case TENANT_ID_FIELD:
                    tenantId = parser.textOrNull();
                    break;
                case PROVISIONED_BY_FIELD:
                    provisionedBy = parser.textOrNull();
                    break;
                case BATCH_JOB_STATUS_FIELD:
                    batchJobStatus = BatchJobStatusMapping.parse(parser);
                    break;
                case AUTH_CONFIG_FIELD:
                    authConfig = OAuth2AuthConfig.fromStored(parser.map());
                    break;
                default:
                    parser.skipChildren();
                    break;
            }
        }
    }

    @Override
    public XContentBuilder toXContent(XContentBuilder builder, Params params) throws IOException {
        builder.startObject();
        if (name != null) {
            builder.field(NAME_FIELD, name);
        }
        if (version != null) {
            builder.field(VERSION_FIELD, version);
        }
        if (description != null) {
            builder.field(DESCRIPTION_FIELD, description);
        }
        if (protocol != null) {
            builder.field(PROTOCOL_FIELD, protocol);
        }
        if (parameters != null) {
            builder.field(PARAMETERS_FIELD, parameters);
        }
        if (authConfig != null) {
            builder.field(AUTH_CONFIG_FIELD, authConfig);
        }
        if (credential != null) {
            builder.field(CREDENTIAL_FIELD, credential);
        }
        if (actions != null) {
            builder.field(ACTIONS_FIELD, actions);
        }
        if (backendRoles != null) {
            builder.field(BACKEND_ROLES_FIELD, backendRoles);
        }
        if (owner != null) {
            builder.field(OWNER_FIELD, owner);
        }
        if (access != null) {
            builder.field(ACCESS_FIELD, access.getValue());
        }
        if (createdTime != null) {
            builder.field(CREATED_TIME_FIELD, createdTime.toEpochMilli());
        }
        if (lastUpdateTime != null) {
            builder.field(LAST_UPDATED_TIME_FIELD, lastUpdateTime.toEpochMilli());
        }
        if (connectorClientConfig != null) {
            builder.field(CLIENT_CONFIG_FIELD, connectorClientConfig);
        }
        if (tenantId != null) {
            builder.field(TENANT_ID_FIELD, tenantId);
        }
        if (provisionedBy != null) {
            builder.field(PROVISIONED_BY_FIELD, provisionedBy);
        }
        if (batchJobStatus != null) {
            builder.field(BATCH_JOB_STATUS_FIELD, batchJobStatus);
        }
        builder.endObject();
        return builder;
    }

    public HttpConnector(String protocol, StreamInput input) throws IOException {
        this.protocol = protocol;
        parseFromStream(input);
    }

    public HttpConnector(StreamInput input) throws IOException {
        this.protocol = input.readString();
        parseFromStream(input);
    }

    private void parseFromStream(StreamInput input) throws IOException {
        Version streamInputVersion = input.getVersion();
        this.name = input.readOptionalString();
        this.version = input.readOptionalString();
        this.description = input.readOptionalString();
        if (input.readBoolean()) {
            parameters = input.readMap(StreamInput::readString, StreamInput::readString);
        }
        if (input.readBoolean()) {
            credential = input.readMap(StreamInput::readString, StreamInput::readString);
        }
        if (input.readBoolean()) {
            actions = new ArrayList<>();
            int size = input.readInt();
            for (int i = 0; i < size; i++) {
                actions.add(new ConnectorAction(input));
            }
        }
        backendRoles = input.readOptionalStringList();
        if (input.readBoolean()) {
            this.access = input.readEnum(AccessMode.class);
        }
        if (input.readBoolean()) {
            this.owner = new User(input);
        }
        this.createdTime = input.readOptionalInstant();
        this.lastUpdateTime = input.readOptionalInstant();
        if (input.readBoolean()) {
            this.connectorClientConfig = new ConnectorClientConfig(input);
        }
        this.tenantId = streamInputVersion.onOrAfter(VERSION_2_19_0) ? input.readOptionalString() : null;
        this.provisionedBy = streamInputVersion.onOrAfter(VERSION_3_7_0) ? input.readOptionalString() : null;
        if (streamInputVersion.onOrAfter(VERSION_3_9_0) && input.readBoolean()) {
            this.batchJobStatus = new BatchJobStatusMapping(input);
        }
        if (streamInputVersion.onOrAfter(MINIMAL_SUPPORTED_VERSION_FOR_CONNECTOR_AUTH) && input.readBoolean()) {
            this.authConfig = new OAuth2AuthConfig(input);
        }
    }

    @Override
    public void writeTo(StreamOutput out) throws IOException {
        Version streamOutputVersion = out.getVersion();
        out.writeString(protocol);
        out.writeOptionalString(name);
        out.writeOptionalString(version);
        out.writeOptionalString(description);
        if (parameters != null) {
            out.writeBoolean(true);
            out.writeMap(parameters, StreamOutput::writeString, StreamOutput::writeString);
        } else {
            out.writeBoolean(false);
        }
        if (credential != null) {
            out.writeBoolean(true);
            out.writeMap(credential, StreamOutput::writeString, StreamOutput::writeString);
        } else {
            out.writeBoolean(false);
        }
        if (actions != null) {
            out.writeBoolean(true);
            out.writeInt(actions.size());
            for (ConnectorAction action : actions) {
                action.writeTo(out);
            }
        } else {
            out.writeBoolean(false);
        }
        out.writeOptionalStringCollection(backendRoles);
        if (access != null) {
            out.writeBoolean(true);
            out.writeEnum(access);
        } else {
            out.writeBoolean(false);
        }
        if (owner != null) {
            out.writeBoolean(true);
            owner.writeTo(out);
        } else {
            out.writeBoolean(false);
        }
        out.writeOptionalInstant(createdTime);
        out.writeOptionalInstant(lastUpdateTime);
        if (connectorClientConfig != null) {
            out.writeBoolean(true);
            connectorClientConfig.writeTo(out);
        } else {
            out.writeBoolean(false);
        }
        if (streamOutputVersion.onOrAfter(VERSION_2_19_0)) {
            out.writeOptionalString(tenantId);
        }
        if (streamOutputVersion.onOrAfter(VERSION_3_7_0)) {
            out.writeOptionalString(provisionedBy);
        }
        if (streamOutputVersion.onOrAfter(VERSION_3_9_0)) {
            if (batchJobStatus != null) {
                out.writeBoolean(true);
                batchJobStatus.writeTo(out);
            } else {
                out.writeBoolean(false);
            }
        }
        if (streamOutputVersion.onOrAfter(MINIMAL_SUPPORTED_VERSION_FOR_CONNECTOR_AUTH)) {
            out.writeBoolean(authConfig != null);
            if (authConfig != null) {
                authConfig.writeTo(out);
            }
        }
    }

    @Override
    public void update(MLCreateConnectorInput updateContent) {
        if (updateContent.getName() != null) {
            this.name = updateContent.getName();
        }
        if (updateContent.getDescription() != null) {
            this.description = updateContent.getDescription();
        }
        if (updateContent.getVersion() != null) {
            this.version = updateContent.getVersion();
        }
        if (updateContent.getProtocol() != null) {
            this.protocol = updateContent.getProtocol();
        }
        if (updateContent.getParameters() != null && !updateContent.getParameters().isEmpty()) {
            if (parameters == null) {
                parameters = new HashMap<>();
            }
            parameters.putAll(updateContent.getParameters());
        }
        // The request object is the whole configuration; the stored members it lacks are marked as removed.
        if (updateContent.getAuthConfig() != null) {
            this.authConfig = updateContent.getAuthConfig().replacing(this.authConfig);
        }
        if (updateContent.getCredential() != null && !updateContent.getCredential().isEmpty()) {
            this.credential = updateContent.getCredential();
        }
        if (updateContent.getActions() != null) {
            this.actions = updateContent.getActions();
        }
        if (updateContent.getBackendRoles() != null) {
            this.backendRoles = updateContent.getBackendRoles();
        }
        if (updateContent.getAccess() != null) {
            this.access = updateContent.getAccess();
        }
        if (updateContent.getConnectorClientConfig() != null) {
            this.connectorClientConfig = updateContent.getConnectorClientConfig();
        }
        if (updateContent.getBatchJobStatus() != null) {
            this.batchJobStatus = updateContent.getBatchJobStatus();
        }
    }

    @Override
    public <T> T createPayload(String action, Map<String, String> parameters) {
        Optional<ConnectorAction> connectorAction = findAction(action);
        if (connectorAction.isPresent() && connectorAction.get().getRequestBody() != null) {
            String payload = connectorAction.get().getRequestBody();
            payload = fillNullParameters(parameters, payload);
            parseParameters(parameters);
            StringSubstitutor substitutor = new StringSubstitutor(parameters, "${parameters.", "}");
            payload = substitutor.replace(payload);

            if (!isJsonOrNdjson(payload)) {
                throw new IllegalArgumentException("Invalid payload: " + payload);
            } else if (neededStreamParameterInPayload(parameters)) {
                if (isJson(payload)) {
                    JsonObject jsonObject = JsonParser.parseString(payload).getAsJsonObject();
                    jsonObject.addProperty("stream", true);
                    payload = jsonObject.toString();
                }
            }
            if (parameters != null && isJson(payload) && connectorAction.get().isSupportsStructuredOutput()) {
                payload = injectStructuredOutputParams(parameters, payload);
            }
            return (T) payload;
        }
        return (T) parameters.get("http_body");
    }

    // Convention: parameters named _<fieldname>_json inject/replace a top-level JSON object field;
    // parameters named _<fieldname>_additions_json merge into an existing top-level JSON object field.
    // Both conventions require: (a) the payload is a JSON object (array payloads are left untouched),
    // (b) a non-empty, allowlisted field name, and (c) a valid JSON object value string.
    // Replacements (_X_json) are applied before merges (_X_additions_json) so behaviour is
    // deterministic when both are present for the same field.
    // Collision semantics: keys already present in the target object are preserved — the operation
    // is strictly additive. Use _<field>_json (full replacement) to override existing keys.
    // Note: matched parameters are read but not removed from the map.
    private String injectStructuredOutputParams(Map<String, String> parameters, String payload) {
        JsonElement parsed = JsonParser.parseString(payload);
        if (!parsed.isJsonObject())
            return payload;
        JsonObject body = parsed.getAsJsonObject();
        boolean modified = false;

        // Pass 1: _<field>_json — inject or replace a top-level field
        // Without this skip, allowlist still prevents Pass 1 from processing *_additions_json keys, but explicit is safer.
        for (Map.Entry<String, String> entry : parameters.entrySet()) {
            if (entry.getKey().endsWith("_additions_json"))
                continue;
            String fieldName = allowedFieldName(entry.getKey(), "_json");
            JsonObject value = asJsonObject(entry.getValue());
            if (fieldName == null || value == null)
                continue;
            body.add(fieldName, value);
            modified = true;
        }

        // Pass 2: _<field>_additions_json — merge into an existing top-level object
        for (Map.Entry<String, String> entry : parameters.entrySet()) {
            String fieldName = allowedFieldName(entry.getKey(), "_additions_json");
            JsonObject additions = asJsonObject(entry.getValue());
            if (fieldName == null || additions == null)
                continue;
            JsonObject target = body.has(fieldName) && body.get(fieldName).isJsonObject()
                ? body.getAsJsonObject(fieldName)
                : new JsonObject();
            additions.entrySet().forEach(e -> {
                if (!target.has(e.getKey()))
                    target.add(e.getKey(), e.getValue());
            });
            body.add(fieldName, target);
            modified = true;
        }

        return modified ? body.toString() : payload;
    }

    /** Returns the allowlisted field name encoded in a _&lt;field&gt;_&lt;suffix&gt; key, or null if invalid. */
    private static String allowedFieldName(String key, String suffix) {
        if (!key.startsWith("_") || !key.endsWith(suffix))
            return null;
        int end = key.length() - suffix.length();
        if (end <= 1)
            return null;
        String fieldName = key.substring(1, end);
        return STRUCTURED_OUTPUT_ALLOWED_FIELDS.contains(fieldName) ? fieldName : null;
    }

    /** Parses a JSON string as an object, returning null if absent, invalid, or not an object. */
    private static JsonObject asJsonObject(String json) {
        if (json == null || !isJson(json))
            return null;
        JsonElement el = JsonParser.parseString(json);
        return el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private boolean neededStreamParameterInPayload(Map<String, String> parameters) {
        if (parameters == null) {
            return false;
        }

        boolean isStream = parameters.containsKey("stream");
        if (!isStream) {
            return false;
        }

        String llmInterface = parameters.get("_llm_interface");
        if (StringUtils.isBlank(llmInterface)) {
            return false;
        }

        llmInterface = llmInterface.trim().toLowerCase(Locale.ROOT);
        llmInterface = StringEscapeUtils.unescapeJava(llmInterface);
        switch (llmInterface) {
            case LLM_INTERFACE_OPENAI_V1_CHAT_COMPLETIONS:
                return true;
            default:
                return false;
        }
    }

    protected String fillNullParameters(Map<String, String> parameters, String payload) {
        List<String> bodyParams = findStringParametersWithNullDefaultValue(payload);
        String newPayload = payload;
        for (String key : bodyParams) {
            if (!parameters.containsKey(key) || parameters.get(key) == null) {
                newPayload = newPayload.replace("\"${parameters." + key + ":-null}\"", "null");
            }
        }
        return newPayload;
    }

    private List<String> findStringParametersWithNullDefaultValue(String input) {
        String regex = "\"\\$\\{parameters\\.(\\w+):-null}\"";
        Pattern pattern = Pattern.compile(regex);
        Matcher matcher = pattern.matcher(input);

        List<String> paramList = new ArrayList<>();
        while (matcher.find()) {
            String parameterValue = matcher.group(1);
            paramList.add(parameterValue);
        }
        return paramList;
    }

    @Override
    public Connector cloneConnector() {
        try (BytesStreamOutput bytesStreamOutput = new BytesStreamOutput()) {
            this.writeTo(bytesStreamOutput);
            StreamInput streamInput = bytesStreamOutput.bytes().streamInput();
            return new HttpConnector(streamInput);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public String getActionHttpMethod(String action) {
        return findAction(action).get().getMethod();
    }

    @Override
    protected Map<String, String> getAllHeaders(String action) {
        Optional<ConnectorAction> connectorAction = findAction(action);
        return connectorAction.map(ConnectorAction::getHeaders).orElse(null);
    }
}

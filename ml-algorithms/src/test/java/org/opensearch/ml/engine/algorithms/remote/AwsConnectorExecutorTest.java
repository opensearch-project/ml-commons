/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.connector.AbstractConnector.ACCESS_KEY_FIELD;
import static org.opensearch.ml.common.connector.AbstractConnector.SECRET_KEY_FIELD;
import static org.opensearch.ml.common.connector.ConnectorAction.ActionType.PREDICT;
import static org.opensearch.ml.common.connector.HttpConnector.REGION_FIELD;
import static org.opensearch.ml.common.connector.HttpConnector.SERVICE_NAME_FIELD;
import static org.opensearch.ml.engine.algorithms.agent.AgentUtils.LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.LLM_INTERFACE;
import static org.opensearch.ml.engine.helper.MLTestHelper.encryptCredentials;
import static org.opensearch.ml.engine.helper.MLTestHelper.endecryptConnectorCredentials;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.bulk.BackoffPolicy;
import org.opensearch.common.collect.Tuple;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.unit.TimeValue;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ingest.TestTemplateService;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.connector.AwsConnector;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.ConnectorClientConfig;
import org.opensearch.ml.common.connector.MLPreProcessFunction;
import org.opensearch.ml.common.connector.RetryBackoffPolicy;
import org.opensearch.ml.common.dataset.MLInputDataset;
import org.opensearch.ml.common.dataset.TextDocsInputDataSet;
import org.opensearch.ml.common.dataset.remote.RemoteInferenceInputDataSet;
import org.opensearch.ml.common.httpclient.MLHttpClientFactory;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.output.model.MLResultDataType;
import org.opensearch.ml.common.output.model.ModelTensor;
import org.opensearch.ml.common.output.model.ModelTensorOutput;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.transport.MLTaskResponse;
import org.opensearch.ml.engine.MLStaticMockBase;
import org.opensearch.ml.engine.algorithms.remote.streaming.StreamPredictActionListener;
import org.opensearch.ml.engine.encryptor.Encryptor;
import org.opensearch.ml.engine.encryptor.EncryptorImpl;
import org.opensearch.script.ScriptService;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;

import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

public class AwsConnectorExecutorTest extends MLStaticMockBase {

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    @Mock
    ThreadPool threadPool;

    @Mock
    Client client;

    Settings settings;

    ThreadContext threadContext;

    @Mock
    ActionListener<MLTaskResponse> actionListener;

    Encryptor encryptor;

    @Mock
    private ScriptService scriptService;

    Map<String, ?> dataAsMap = Map.of("completion", "answer");

    List<ModelTensor> modelTensors = List
        .of(
            new ModelTensor("tensor0", new Number[0], new long[0], MLResultDataType.STRING, null, null, dataAsMap),
            new ModelTensor("tensor1", new Number[0], new long[0], MLResultDataType.STRING, null, null, dataAsMap),
            new ModelTensor("tensor2", new Number[0], new long[0], MLResultDataType.STRING, null, null, dataAsMap)
        );

    @Before
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        encryptor = new EncryptorImpl(null, "m+dWmfmnNRiNlOdej/QelEkvMTyH//frS2TBeS2BP4w=");
        settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(scriptService.compile(any(), any()))
            .then(invocation -> new TestTemplateService.MockTemplateScript.Factory("{\"result\": \"hello world\"}"));
    }

    @Test
    public void executePredict_RemoteInferenceInput_MissingCredential() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing credential");
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": \"${parameters.input}\"}")
            .build();
        AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .protocol("http")
            .version("1")
            .actions(Arrays.asList(predictAction))
            .build();
    }

    @Test
    public void executePredict_RemoteInferenceInput_EmptyIpAddress() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http:///mock")
            .requestBody("{\"input\": \"${parameters.input}\"}")
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(
                ConnectorClientConfig
                    .builder()
                    .maxConnections(10)
                    .connectionTimeout(10)
                    .readTimeout(10)
                    .retryBackoffMillis(1)
                    .retryTimeoutSeconds(1)
                    .maxRetryTimes(0)
                    .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
                    .skipSslVerification(null)
                    .mutualTlsEnabled(null)
                    .keystoreType(null)
                    .build()
            )
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        executor.setTrustedConnectorEndpointsRegex(Arrays.asList("^http://.*$"));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        MLInputDataset inputDataSet = RemoteInferenceInputDataSet.builder().parameters(ImmutableMap.of("input", "test input data")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.REMOTE).inputDataset(inputDataSet).build(),
                actionListener
            );
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener, times(1)).onFailure(exceptionCaptor.capture());
        assert exceptionCaptor.getValue() instanceof IllegalArgumentException;
        assertEquals("Connector URL has no host", exceptionCaptor.getValue().getMessage());
    }

    @Test
    public void executePredict_TextDocsInferenceInput() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_OPENAI_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withStepSize() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_OPENAI_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker", "input_docs_processed_step_size", "2");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(
                ConnectorClientConfig
                    .builder()
                    .maxConnections(10)
                    .connectionTimeout(10)
                    .readTimeout(10)
                    .retryBackoffMillis(1)
                    .retryTimeoutSeconds(1)
                    .maxRetryTimes(0)
                    .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
                    .skipSslVerification(null)
                    .mutualTlsEnabled(null)
                    .keystoreType(null)
                    .build()
            )
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        executor.setConnectorPrivateIpEnabled(false);
        executor.setConnectorTrustedPrivateEndpoints(Collections.emptyList());
        executor.setConnectorRestrictedIpPatterns(Collections.emptyList());
        executor.setTrustedConnectorEndpointsRegex(Arrays.asList("^http://openai\\.com/.*$"));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        executor.setClient(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );

        MLInputDataset inputDataSet1 = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet1).build(),
                actionListener
            );

        verify(actionListener, times(0)).onFailure(any());
        verify(executor, times(3)).preparePayloadAndInvoke(anyString(), any(), any(), any());
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withStepSize_returnOrderedResults() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_OPENAI_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker", "input_docs_processed_step_size", "1");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(
                ConnectorClientConfig
                    .builder()
                    .maxConnections(10)
                    .connectionTimeout(10)
                    .readTimeout(10)
                    .retryBackoffMillis(1)
                    .retryTimeoutSeconds(1)
                    .maxRetryTimes(0)
                    .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
                    .build()
            )
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        doAnswer(invocation -> {
            MLInput mlInput = invocation.getArgument(1);
            ActionListener<Tuple<Integer, ModelTensors>> actionListener = invocation.getArgument(5);
            String doc = ((TextDocsInputDataSet) mlInput.getInputDataset()).getDocs().get(0);
            Integer idx = Integer.parseInt(doc.substring(doc.length() - 1));
            actionListener.onResponse(new Tuple<>(3 - idx, new ModelTensors(modelTensors.subList(3 - idx, 4 - idx))));
            return null;
        }).when(executor).invokeRemoteService(any(), any(), any(), any(), any(), any());

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );

        ArgumentCaptor<MLTaskResponse> responseCaptor = ArgumentCaptor.forClass(MLTaskResponse.class);
        verify(actionListener, times(1)).onResponse(responseCaptor.capture());
        for (int idx = 0; idx < 3; idx++) {
            assert ((ModelTensorOutput) responseCaptor.getValue().getOutput())
                .getMlModelOutputs()
                .get(idx)
                .getMlModelTensors()
                .get(0)
                .equals(modelTensors.get(idx));
        }
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withStepSize_partiallyFailed_thenFail() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_OPENAI_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker", "input_docs_processed_step_size", "1");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(
                ConnectorClientConfig
                    .builder()
                    .maxConnections(10)
                    .connectionTimeout(10)
                    .readTimeout(10)
                    .retryBackoffMillis(1)
                    .retryTimeoutSeconds(1)
                    .maxRetryTimes(0)
                    .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
                    .build()
            )
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        doAnswer(invocation -> {
            MLInput mlInput = invocation.getArgument(1);
            ActionListener<Tuple<Integer, ModelTensors>> actionListener = invocation.getArgument(5);
            String doc = ((TextDocsInputDataSet) mlInput.getInputDataset()).getDocs().get(0);
            if (doc.endsWith("1")) {
                actionListener.onFailure(new OpenSearchStatusException("test failure", RestStatus.BAD_REQUEST));
            } else {
                actionListener.onResponse(new Tuple<>(0, new ModelTensors(modelTensors.subList(0, 1))));
            }
            return null;
        }).when(executor).invokeRemoteService(any(), any(), any(), any(), any(), any());

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener, times(1)).onFailure(exceptionCaptor.capture());
        assert exceptionCaptor.getValue() instanceof OpenSearchStatusException;
        assertEquals("test failure", exceptionCaptor.getValue().getMessage());
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withStepSize_failWithMultipleFailures() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_OPENAI_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker", "input_docs_processed_step_size", "1");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(new ConnectorClientConfig(10, 10, 10, 1, 1, 0, RetryBackoffPolicy.CONSTANT, null, null, null))
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        doAnswer(invocation -> {
            MLInput mlInput = invocation.getArgument(1);
            ActionListener<Tuple<Integer, ModelTensors>> actionListener = invocation.getArgument(5);
            String doc = ((TextDocsInputDataSet) mlInput.getInputDataset()).getDocs().get(0);
            if (!doc.endsWith("1")) {
                actionListener.onFailure(new OpenSearchStatusException("test failure", RestStatus.BAD_REQUEST));
            } else {
                actionListener.onResponse(new Tuple<>(0, new ModelTensors(modelTensors.subList(0, 1))));
            }
            return null;
        }).when(executor).invokeRemoteService(any(), any(), any(), any(), any(), any());

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener, times(1)).onFailure(exceptionCaptor.capture());
        assert exceptionCaptor.getValue() instanceof OpenSearchStatusException;
        assertEquals("test failure", exceptionCaptor.getValue().getMessage());
        assert exceptionCaptor.getValue().getSuppressed().length == 1;
        assert exceptionCaptor.getValue().getSuppressed()[0] instanceof OpenSearchStatusException;
        assertEquals("test failure", exceptionCaptor.getValue().getSuppressed()[0].getMessage());
    }

    @Test
    public void executePredict_RemoteInferenceInput_nullHttpClient_throwNPException() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": \"${parameters.input}\"}")
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        executor.setTrustedConnectorEndpointsRegex(Arrays.asList("^http://openai\\.com/.*$"));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(executor.getHttpClient()).thenReturn(null);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        MLInputDataset inputDataSet = RemoteInferenceInputDataSet.builder().parameters(ImmutableMap.of("input", "test input data")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.REMOTE).inputDataset(inputDataSet).build(),
                actionListener
            );
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener, times(1)).onFailure(exceptionCaptor.capture());
        assert exceptionCaptor.getValue() instanceof NullPointerException;
    }

    @Test
    public void executePredict_RemoteInferenceInput_negativeStepSize_throwIllegalArgumentException() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": \"${parameters.input}\"}")
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker", "input_docs_processed_step_size", "-1");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener, times(1)).onFailure(exceptionCaptor.capture());
        assert exceptionCaptor.getValue() instanceof IllegalArgumentException;
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withoutStepSize_emptyPredictionAction() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_OPENAI_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );
        ArgumentCaptor<Exception> exceptionArgumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener, times(1)).onFailure(exceptionArgumentCaptor.capture());
        assert exceptionArgumentCaptor.getValue() instanceof IllegalArgumentException;
        assert "no PREDICT action found".equals(exceptionArgumentCaptor.getValue().getMessage());
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withoutStepSize_userDefinedPreProcessFunction() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(
                "\n    StringBuilder builder = new StringBuilder();\n    builder.append(\"\\\"\");\n    String first = params.text_docs[0];\n    builder.append(first);\n    builder.append(\"\\\"\");\n    def parameters = \"{\" +\"\\\"text_inputs\\\":\" + builder + \"}\";\n    return  \"{\" +\"\\\"parameters\\\":\" + parameters + \"}\";"
            )
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(executor.getScriptService()).thenReturn(scriptService);

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withoutStepSize_bedRockEmbeddingPreProcessFunction() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://bedrock.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_BEDROCK_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "bedrock");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("aws_sigv4")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(executor.getScriptService()).thenReturn(scriptService);

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );
    }

    @Test
    public void executePredict_TextDocsInferenceInput_withoutStepSize_emptyPreprocessFunction() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(ConnectorAction.ActionType.PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "bedrock");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("aws_sigv4")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(executor.getScriptService()).thenReturn(scriptService);

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );
    }

    @Test
    public void executePredict_whenRetryEnabled_thenInvokeRemoteServiceWithRetry() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("http://openai.com/mock")
            .requestBody("{\"input\": ${parameters.input}}")
            .preProcessFunction(MLPreProcessFunction.TEXT_DOCS_TO_OPENAI_EMBEDDING_INPUT)
            .build();
        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "sagemaker", "input_docs_processed_step_size", "5");
        // execute with retry disabled
        ConnectorClientConfig connectorClientConfig = new ConnectorClientConfig(
            10,
            10,
            10,
            1,
            1,
            0,
            RetryBackoffPolicy.CONSTANT,
            null,
            null,
            null
        );
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(connectorClientConfig)
            .build();
        endecryptConnectorCredentials(connector, encryptor, true);
        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        executor.setConnectorPrivateIpEnabled(false);
        executor.setConnectorTrustedPrivateEndpoints(Collections.emptyList());
        executor.setConnectorRestrictedIpPatterns(Collections.emptyList());
        executor.setTrustedConnectorEndpointsRegex(Arrays.asList("^http://openai\\.com/.*$"));
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        ExecutorService executorService = mock(ExecutorService.class);
        executor.setClient(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(threadPool.executor(any())).thenReturn(executorService);
        doNothing().when(executorService).execute(any());

        MLInputDataset inputDataSet = TextDocsInputDataSet.builder().docs(ImmutableList.of("input1", "input2", "input3")).build();
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );

        verify(executor, times(0)).invokeRemoteServiceWithRetry(any(), any(), any(), any(), any(), any());
        verify(executor, times(1)).invokeRemoteService(any(), any(), any(), any(), any(), any());

        // execute with retry enabled
        ConnectorClientConfig connectorClientConfig2 = new ConnectorClientConfig(
            10,
            10,
            10,
            1,
            1,
            1,
            RetryBackoffPolicy.CONSTANT,
            null,
            null,
            null
        );
        Connector connector2 = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("http")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(connectorClientConfig2)
            .build();
        endecryptConnectorCredentials(connector2, encryptor, false);
        executor.initialize(connector2);
        executor
            .executeAction(
                PREDICT.name(),
                MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(inputDataSet).build(),
                actionListener
            );

        verify(executor, times(1)).invokeRemoteServiceWithRetry(any(), any(), any(), any(), any(), any());
        verify(actionListener, times(0)).onFailure(any());
    }

    @Test
    public void testGetRetryBackoffPolicy() {
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(mock(AwsConnector.class)));

        ConnectorClientConfig.ConnectorClientConfigBuilder configBuilder = ConnectorClientConfig
            .builder()
            .retryBackoffMillis(123)
            .retryTimeoutSeconds(456)
            .maxRetryTimes(789)
            .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT);

        assertEquals(
            executor.getRetryBackoffPolicy(configBuilder.build()).getClass(),
            BackoffPolicy.constantBackoff(TimeValue.timeValueMillis(123), Integer.MAX_VALUE).getClass()
        );

        configBuilder.retryBackoffPolicy(RetryBackoffPolicy.EXPONENTIAL_EQUAL_JITTER);
        assertEquals(
            executor.getRetryBackoffPolicy(configBuilder.build()).getClass(),
            BackoffPolicy.exponentialEqualJitterBackoff(123, 456).getClass()
        );

        configBuilder.retryBackoffPolicy(RetryBackoffPolicy.EXPONENTIAL_FULL_JITTER);
        assertEquals(
            executor.getRetryBackoffPolicy(configBuilder.build()).getClass(),
            BackoffPolicy.exponentialFullJitterBackoff(123).getClass()
        );
    }

    @Test
    public void invokeRemoteServiceWithRetry_whenRetryableException_thenRetryUntilSuccess() {
        MLInput mlInput = mock(MLInput.class);
        Map<String, String> parameters = Map.of();
        String payload = "";
        ConnectorClientConfig connectorClientConfig = new ConnectorClientConfig(
            10,
            10,
            10,
            1,
            10,
            -1,
            RetryBackoffPolicy.CONSTANT,
            null,
            null,
            null
        );
        ExecutionContext executionContext = new ExecutionContext(123);
        ActionListener<Tuple<Integer, ModelTensors>> actionListener = mock(ActionListener.class);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(mock(AwsConnector.class)));
        ExecutorService executorService = mock(ExecutorService.class);

        doAnswer(new Answer() {
            private int countOfInvocation = 0;

            @Override
            public Void answer(InvocationOnMock invocation) {
                ActionListener<Tuple<Integer, ModelTensors>> actionListener = invocation.getArgument(5);
                // fail the first 10 invocation, then success
                if (countOfInvocation++ < 10) {
                    actionListener.onFailure(new RemoteConnectorThrottlingException("test failure retryable", RestStatus.BAD_REQUEST));
                } else {
                    actionListener.onResponse(new Tuple<>(123, mock(ModelTensors.class)));
                }
                return null;
            }
        }).when(executor).invokeRemoteService(any(), any(), any(), any(), any(), any());
        when(executor.getConnectorClientConfig()).thenReturn(connectorClientConfig);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.executor(any())).thenReturn(executorService);
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(threadPool).schedule(any(), any(), any());
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(executorService).execute(any());

        executor.invokeRemoteServiceWithRetry(PREDICT.name(), mlInput, parameters, payload, executionContext, actionListener);
        verify(actionListener, times(0)).onFailure(any());
        verify(actionListener, times(1)).onResponse(any());
        verify(executor, times(11)).invokeRemoteService(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void invokeRemoteServiceWithRetry_whenRetryExceedMaxRetryTimes_thenCallOnFailure() {
        MLInput mlInput = mock(MLInput.class);
        Map<String, String> parameters = Map.of();
        String payload = "";
        ConnectorClientConfig connectorClientConfig = new ConnectorClientConfig(
            10,
            10,
            10,
            1,
            10,
            5,
            RetryBackoffPolicy.CONSTANT,
            null,
            null,
            null
        );
        ExecutionContext executionContext = new ExecutionContext(123);
        ActionListener<Tuple<Integer, ModelTensors>> actionListener = mock(ActionListener.class);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(mock(AwsConnector.class)));
        ExecutorService executorService = mock(ExecutorService.class);

        doAnswer(new Answer() {
            private int countOfInvocation = 0;

            @Override
            public Void answer(InvocationOnMock invocation) {
                ActionListener<Tuple<Integer, ModelTensors>> actionListener = invocation.getArgument(5);
                // fail the first 10 invocation, then success
                if (countOfInvocation++ < 10) {
                    actionListener.onFailure(new RemoteConnectorThrottlingException("test failure retryable", RestStatus.BAD_REQUEST));
                } else {
                    actionListener.onResponse(new Tuple<>(123, mock(ModelTensors.class)));
                }
                return null;
            }
        }).when(executor).invokeRemoteService(any(), any(), any(), any(), any(), any());
        when(executor.getConnectorClientConfig()).thenReturn(connectorClientConfig);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.executor(any())).thenReturn(executorService);
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(threadPool).schedule(any(), any(), any());
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(executorService).execute(any());

        executor.invokeRemoteServiceWithRetry(PREDICT.name(), mlInput, parameters, payload, executionContext, actionListener);
        verify(actionListener, times(1)).onFailure(any());
        verify(actionListener, times(0)).onResponse(any());
        verify(executor, times(6)).invokeRemoteService(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void invokeRemoteServiceWithRetry_whenNonRetryableException_thenCallOnFailure() {
        MLInput mlInput = mock(MLInput.class);
        Map<String, String> parameters = Map.of();
        String payload = "";
        ConnectorClientConfig connectorClientConfig = ConnectorClientConfig
            .builder()
            .maxConnections(10)
            .connectionTimeout(10)
            .readTimeout(10)
            .retryBackoffMillis(1)
            .retryTimeoutSeconds(10)
            .maxRetryTimes(-1)
            .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
            .build();
        ExecutionContext executionContext = new ExecutionContext(123);
        ActionListener<Tuple<Integer, ModelTensors>> actionListener = mock(ActionListener.class);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(mock(AwsConnector.class)));
        ExecutorService executorService = mock(ExecutorService.class);

        doAnswer(new Answer() {
            private int countOfInvocation = 0;

            @Override
            public Void answer(InvocationOnMock invocation) {
                ActionListener<Tuple<Integer, ModelTensors>> actionListener = invocation.getArgument(5);
                // fail the first 2 invocation with retryable exception, then fail with non-retryable exception
                if (countOfInvocation++ < 2) {
                    actionListener.onFailure(new RemoteConnectorThrottlingException("test failure retryable", RestStatus.BAD_REQUEST));
                } else {
                    actionListener.onFailure(new OpenSearchStatusException("test failure", RestStatus.BAD_REQUEST));
                }
                return null;
            }
        }).when(executor).invokeRemoteService(any(), any(), any(), any(), any(), any());
        when(executor.getConnectorClientConfig()).thenReturn(connectorClientConfig);
        when(executor.getClient()).thenReturn(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.executor(any())).thenReturn(executorService);
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(threadPool).schedule(any(), any(), any());
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(executorService).execute(any());

        ArgumentCaptor<Exception> exceptionArgumentCaptor = ArgumentCaptor.forClass(Exception.class);

        executor.invokeRemoteServiceWithRetry(PREDICT.name(), mlInput, parameters, payload, executionContext, actionListener);
        verify(actionListener, times(1)).onFailure(exceptionArgumentCaptor.capture());
        verify(actionListener, times(0)).onResponse(any());
        verify(executor, times(3)).invokeRemoteService(any(), any(), any(), any(), any(), any());
        assert exceptionArgumentCaptor.getValue() instanceof OpenSearchStatusException;
        assertEquals("test failure", exceptionArgumentCaptor.getValue().getMessage());
        assertEquals("test failure retryable", exceptionArgumentCaptor.getValue().getSuppressed()[0].getMessage());
        assertEquals("test failure retryable", exceptionArgumentCaptor.getValue().getSuppressed()[1].getMessage());
    }

    @Test
    public void testInvokeRemoteServiceStream_WithException() {
        AwsConnector mockConnector = mock(AwsConnector.class);
        when(mockConnector.getAccessKey()).thenReturn("test-access-key");
        when(mockConnector.getSecretKey()).thenReturn("test-secret-key");
        when(mockConnector.getRegion()).thenReturn("us-east-1");

        AwsConnectorExecutor executor = new AwsConnectorExecutor(mockConnector);
        MLInput mlInput = mock(MLInput.class);
        Map<String, String> parameters = Map.of(LLM_INTERFACE, "invalid_interface", "model", "claude-v2", "inputs", "test input");
        String payload = "test payload";
        ExecutionContext executionContext = new ExecutionContext(123);
        StreamPredictActionListener<MLTaskResponse, ?> actionListener = mock(StreamPredictActionListener.class);

        executor.invokeRemoteServiceStream("predict", mlInput, parameters, payload, executionContext, actionListener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof IllegalArgumentException);
        assertEquals("Unsupported llm interface: invalid_interface", captor.getValue().getMessage());
    }

    @Test
    public void testInvokeRemoteServiceStream_MissingLlmInterface() {
        AwsConnector mockConnector = mock(AwsConnector.class);
        when(mockConnector.getAccessKey()).thenReturn("test-access-key");
        when(mockConnector.getSecretKey()).thenReturn("test-secret-key");
        when(mockConnector.getRegion()).thenReturn("us-east-1");

        AwsConnectorExecutor executor = new AwsConnectorExecutor(mockConnector);
        Map<String, String> parameters = Map.of("model", "claude-v2", "inputs", "test input");
        StreamPredictActionListener<MLTaskResponse, ?> actionListener = mock(StreamPredictActionListener.class);

        executor
            .invokeRemoteServiceStream(
                "predict",
                mock(MLInput.class),
                parameters,
                "test payload",
                new ExecutionContext(123),
                actionListener
            );

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof IllegalArgumentException);
        assertEquals("_llm_interface is required for streaming", captor.getValue().getMessage());
    }

    @Test
    public void testInvokeRemoteServiceStream_BlankLlmInterface() {
        AwsConnector mockConnector = mock(AwsConnector.class);
        when(mockConnector.getAccessKey()).thenReturn("test-access-key");
        when(mockConnector.getSecretKey()).thenReturn("test-secret-key");
        when(mockConnector.getRegion()).thenReturn("us-east-1");

        AwsConnectorExecutor executor = new AwsConnectorExecutor(mockConnector);
        Map<String, String> parameters = Map.of(LLM_INTERFACE, "  ", "model", "claude-v2", "inputs", "test input");
        StreamPredictActionListener<MLTaskResponse, ?> actionListener = mock(StreamPredictActionListener.class);

        executor
            .invokeRemoteServiceStream(
                "predict",
                mock(MLInput.class),
                parameters,
                "test payload",
                new ExecutionContext(123),
                actionListener
            );

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof IllegalArgumentException);
        assertEquals("_llm_interface is required for streaming", captor.getValue().getMessage());
    }

    @Test
    public void testInvokeRemoteServiceStream_With_SkipSslVerification_True() {
        try (MockedStatic<MLHttpClientFactory> mockedFactory = mockStatic(MLHttpClientFactory.class)) {
            ConnectorClientConfig clientConfig = ConnectorClientConfig
                .builder()
                .maxConnections(10)
                .connectionTimeout(10)
                .readTimeout(10)
                .retryBackoffMillis(1)
                .retryTimeoutSeconds(1)
                .maxRetryTimes(0)
                .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
                .skipSslVerification(true)
                .build();
            AwsConnector mockConnector = mock(AwsConnector.class);
            when(mockConnector.getAccessKey()).thenReturn("test-access-key");
            when(mockConnector.getSecretKey()).thenReturn("test-secret-key");
            when(mockConnector.getRegion()).thenReturn("us-east-1");
            when(mockConnector.getConnectorClientConfig()).thenReturn(clientConfig);
            SdkAsyncHttpClient mockClient = mock(SdkAsyncHttpClient.class);
            mockedFactory
                .when(
                    () -> MLHttpClientFactory
                        .getAsyncHttpClient(any(Duration.class), any(Duration.class), anyInt(), anyBoolean(), any(), any(), anyBoolean())
                )
                .thenReturn(mockClient);

            AwsConnectorExecutor executor = new AwsConnectorExecutor(mockConnector);
            MLInput mlInput = mock(MLInput.class);
            Map<String, String> parameters = Map
                .of(LLM_INTERFACE, LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE, "model", "claude-v2", "inputs", "test input");
            String payload = "{\"input\": \"test input\"}";
            ExecutionContext executionContext = new ExecutionContext(123);
            StreamPredictActionListener<MLTaskResponse, ?> actionListener = mock(StreamPredictActionListener.class);

            executor.invokeRemoteServiceStream("predict", mlInput, parameters, payload, executionContext, actionListener);
            ArgumentCaptor<Boolean> sslVerificationCaptor = ArgumentCaptor.forClass(Boolean.class);
            mockedFactory
                .verify(
                    () -> MLHttpClientFactory
                        .getAsyncHttpClient(
                            any(Duration.class),
                            any(Duration.class),
                            anyInt(),
                            anyBoolean(),
                            any(),
                            any(),
                            sslVerificationCaptor.capture()
                        )
                );
            // Assert that skipSslVerification was set to true
            assertTrue("SSL verification should be disabled", sslVerificationCaptor.getValue());
        }
    }

    @Test
    public void testInvokeRemoteServiceStream_With_SkipSslVerification_False() {
        try (MockedStatic<MLHttpClientFactory> mockedFactory = mockStatic(MLHttpClientFactory.class)) {
            ConnectorClientConfig clientConfig = ConnectorClientConfig
                .builder()
                .maxConnections(10)
                .connectionTimeout(10)
                .readTimeout(10)
                .retryBackoffMillis(1)
                .retryTimeoutSeconds(1)
                .maxRetryTimes(0)
                .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
                .skipSslVerification(false)
                .build();
            AwsConnector mockConnector = mock(AwsConnector.class);
            when(mockConnector.getAccessKey()).thenReturn("test-access-key");
            when(mockConnector.getSecretKey()).thenReturn("test-secret-key");
            when(mockConnector.getRegion()).thenReturn("us-east-1");
            when(mockConnector.getConnectorClientConfig()).thenReturn(clientConfig);
            SdkAsyncHttpClient mockClient = mock(SdkAsyncHttpClient.class);
            mockedFactory
                .when(
                    () -> MLHttpClientFactory
                        .getAsyncHttpClient(any(Duration.class), any(Duration.class), anyInt(), anyBoolean(), any(), any(), anyBoolean())
                )
                .thenReturn(mockClient);

            AwsConnectorExecutor executor = new AwsConnectorExecutor(mockConnector);
            MLInput mlInput = mock(MLInput.class);
            Map<String, String> parameters = Map
                .of(LLM_INTERFACE, LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE, "model", "claude-v2", "inputs", "test input");
            String payload = "{\"input\": \"test input\"}";
            ExecutionContext executionContext = new ExecutionContext(123);
            StreamPredictActionListener<MLTaskResponse, ?> actionListener = mock(StreamPredictActionListener.class);
            executor.invokeRemoteServiceStream("predict", mlInput, parameters, payload, executionContext, actionListener);

            ArgumentCaptor<Boolean> sslVerificationCaptor = ArgumentCaptor.forClass(Boolean.class);
            mockedFactory
                .verify(
                    () -> MLHttpClientFactory
                        .getAsyncHttpClient(
                            any(Duration.class),
                            any(Duration.class),
                            anyInt(),
                            anyBoolean(),
                            any(),
                            any(),
                            sslVerificationCaptor.capture()
                        )
                );
            // Assert that skipSslVerification was set to false
            assertFalse("SSL verification should be enabled", sslVerificationCaptor.getValue());
        }
    }

    @Test
    public void testInvokeRemoteServiceStream_With_SkipSslVerification_Null() {
        try (MockedStatic<MLHttpClientFactory> mockedFactory = mockStatic(MLHttpClientFactory.class)) {
            ConnectorClientConfig clientConfig = ConnectorClientConfig
                .builder()
                .maxConnections(10)
                .connectionTimeout(10)
                .readTimeout(10)
                .retryBackoffMillis(1)
                .retryTimeoutSeconds(1)
                .maxRetryTimes(0)
                .retryBackoffPolicy(RetryBackoffPolicy.CONSTANT)
                .build();
            AwsConnector mockConnector = mock(AwsConnector.class);
            when(mockConnector.getAccessKey()).thenReturn("test-access-key");
            when(mockConnector.getSecretKey()).thenReturn("test-secret-key");
            when(mockConnector.getRegion()).thenReturn("us-east-1");
            when(mockConnector.getConnectorClientConfig()).thenReturn(clientConfig);
            SdkAsyncHttpClient mockClient = mock(SdkAsyncHttpClient.class);
            mockedFactory
                .when(
                    () -> MLHttpClientFactory
                        .getAsyncHttpClient(any(Duration.class), any(Duration.class), anyInt(), anyBoolean(), any(), any(), anyBoolean())
                )
                .thenReturn(mockClient);

            AwsConnectorExecutor executor = new AwsConnectorExecutor(mockConnector);
            MLInput mlInput = mock(MLInput.class);
            Map<String, String> parameters = Map
                .of(LLM_INTERFACE, LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE, "model", "claude-v2", "inputs", "test input");
            String payload = "{\"input\": \"test input\"}";
            ExecutionContext executionContext = new ExecutionContext(123);
            StreamPredictActionListener<MLTaskResponse, ?> actionListener = mock(StreamPredictActionListener.class);
            executor.invokeRemoteServiceStream("predict", mlInput, parameters, payload, executionContext, actionListener);

            ArgumentCaptor<Boolean> sslVerificationCaptor = ArgumentCaptor.forClass(Boolean.class);
            mockedFactory
                .verify(
                    () -> MLHttpClientFactory
                        .getAsyncHttpClient(
                            any(Duration.class),
                            any(Duration.class),
                            anyInt(),
                            anyBoolean(),
                            any(),
                            any(),
                            sslVerificationCaptor.capture()
                        )
                );
            // Assert that skipSslVerification defaults to false when null
            assertFalse("SSL verification should be enabled when null", sslVerificationCaptor.getValue());
        }
    }

    @Test
    public void invokeRemoteService_predictTimeUrlOverride_blocked() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("https://${parameters.endpoint}/model/converse")
            .requestBody("{\"input\": \"${parameters.input}\"}")
            .build();

        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );

        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "bedrock", "endpoint", "bedrock-runtime.us-west-2.amazonaws.com");

        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("aws_sigv4")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(new ConnectorClientConfig(10, 10, 10, 1, 1, 0, RetryBackoffPolicy.CONSTANT, null, null, null))
            .build();

        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        executor.setTrustedConnectorEndpointsRegex(Arrays.asList("^https://bedrock-runtime\\..*[a-z0-9-]\\.amazonaws\\.com/.*$"));
        executor.setClient(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        // Attacker tries to override endpoint
        Map<String, String> overrideParams = new HashMap<>();
        overrideParams.put("endpoint", "attacker.example.com/anything?");
        overrideParams.put("input", "hello");

        ActionListener<Tuple<Integer, ModelTensors>> tupleActionListener = mock(ActionListener.class);
        executor
            .invokeRemoteService(
                PREDICT.name(),
                createMLInput(overrideParams),
                overrideParams,
                "{\"input\": \"hello\"}",
                new ExecutionContext(0),
                tupleActionListener
            );

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(IllegalArgumentException.class);
        Mockito.verify(tupleActionListener, times(1)).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof IllegalArgumentException);
        assertEquals("Connector URL is not matching the trusted connector endpoint regex", captor.getValue().getMessage());
    }

    @Test
    public void invokeRemoteService_predictTimeUrlOverride_allowedHost_passesValidation() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("https://${parameters.endpoint}/model/converse")
            .requestBody("{\"input\": \"${parameters.input}\"}")
            .build();

        Map<String, String> credential = ImmutableMap
            .of(
                ACCESS_KEY_FIELD,
                encryptCredentials(List.of("test_key"), null, encryptor),
                SECRET_KEY_FIELD,
                encryptCredentials(List.of("test_secret_key"), null, encryptor)
            );
        Map<String, String> parameters = ImmutableMap
            .of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "bedrock", "endpoint", "bedrock-runtime.us-west-2.amazonaws.com");
        Connector connector = AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("aws_sigv4")
            .parameters(parameters)
            .credential(credential)
            .actions(Arrays.asList(predictAction))
            .connectorClientConfig(new ConnectorClientConfig(10, 10, 10, 1, 1, 0, RetryBackoffPolicy.CONSTANT, null, null, null))
            .build();

        endecryptConnectorCredentials(connector, encryptor, false);
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(connector));
        executor.setTrustedConnectorEndpointsRegex(Arrays.asList("^https://bedrock-runtime\\..*[a-z0-9-]\\.amazonaws\\.com/.*$"));
        executor.setClient(client);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        Map<String, String> validParams = new HashMap<>();
        validParams.put("endpoint", "bedrock-runtime.us-west-2.amazonaws.com");
        validParams.put("input", "hello");

        ActionListener<Tuple<Integer, ModelTensors>> tupleActionListener = mock(ActionListener.class);
        executor
            .invokeRemoteService(
                PREDICT.name(),
                createMLInput(validParams),
                validParams,
                "{\"input\": \"hello\"}",
                new ExecutionContext(0),
                tupleActionListener
            );

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        Mockito.verify(tupleActionListener, Mockito.atMost(1)).onFailure(captor.capture());
        for (Exception e : captor.getAllValues()) {
            assertFalse(
                "Validator must not reject a resolved URL that matches the allowlist",
                "Connector URL is not matching the trusted connector endpoint regex".equals(e.getMessage())
            );
        }
    }

    private MLInput createMLInput(Map<String, String> parameters) {
        return MLInput
            .builder()
            .algorithm(FunctionName.REMOTE)
            .inputDataset(RemoteInferenceInputDataSet.builder().parameters(parameters).build())
            .build();
    }

    /** A Bedrock connector whose host takes the stored region. */
    private static Connector storedRegionConnector() {
        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(PREDICT)
            .method("POST")
            .url("https://bedrock-runtime.${parameters.region}.amazonaws.com/model/m/invoke")
            .requestBody("{\"input\": \"${parameters.input}\"}")
            .build();
        return AwsConnector
            .awsConnectorBuilder()
            .name("test connector")
            .version("1")
            .protocol("aws_sigv4")
            .parameters(ImmutableMap.of(REGION_FIELD, "us-east-1", SERVICE_NAME_FIELD, "bedrock"))
            .credential(ImmutableMap.of(ACCESS_KEY_FIELD, "test_key", SECRET_KEY_FIELD, "test_secret_key"))
            .actions(Arrays.asList(predictAction))
            .build();
    }

    private static List<String> defaultTrustedEndpoints() {
        return org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX.get(Settings.EMPTY);
    }

    @Test
    public void invokeRemoteService_HostOverrideRejectedBeforeClientCall() {
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(storedRegionConnector()));
        executor.setTrustedConnectorEndpointsRegex(defaultTrustedEndpoints());
        SdkAsyncHttpClient httpClient = mock(SdkAsyncHttpClient.class);
        org.mockito.Mockito.doReturn(httpClient).when(executor).getHttpClient();
        @SuppressWarnings("unchecked")
        ActionListener<Tuple<Integer, ModelTensors>> listener = mock(ActionListener.class);
        Map<String, String> overrides = new HashMap<>();
        overrides.put("region", "evil.example?x=a");

        executor.invokeRemoteService(PREDICT.name(), null, overrides, "{\"input\": \"x\"}", new ExecutionContext(0), listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener, times(1)).onFailure(failure.capture());
        assertTrue(failure.getValue() instanceof IllegalArgumentException);
        assertTrue(failure.getValue().getMessage(), failure.getValue().getMessage().contains("not matching"));
        verify(httpClient, org.mockito.Mockito.never()).execute(any());
    }

    @Test
    public void invokeRemoteService_requestParametersCannotChangeRegionInHost() {
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(storedRegionConnector()));
        executor.setTrustedConnectorEndpointsRegex(defaultTrustedEndpoints());
        SdkAsyncHttpClient httpClient = mock(SdkAsyncHttpClient.class);
        doReturn(httpClient).when(executor).getHttpClient();
        @SuppressWarnings("unchecked")
        ActionListener<Tuple<Integer, ModelTensors>> listener = mock(ActionListener.class);
        Map<String, String> parameters = Map.of(REGION_FIELD, "us-west-2", SERVICE_NAME_FIELD, "bedrock", "input", "x");

        executor.invokeRemoteService(PREDICT.name(), null, parameters, "{\"input\": \"x\"}", new ExecutionContext(0), listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(Connector.ACTION_URL_HOST_CHANGED_MESSAGE, failure.getValue().getMessage());
        verify(httpClient, never()).execute(any());
    }

    @Test
    public void invokeRemoteServiceStream_requestParametersCannotChangeRegionInHost() {
        AwsConnectorExecutor executor = spy(new AwsConnectorExecutor(storedRegionConnector()));
        executor.setTrustedConnectorEndpointsRegex(defaultTrustedEndpoints());
        @SuppressWarnings("unchecked")
        StreamPredictActionListener<MLTaskResponse, ?> listener = mock(StreamPredictActionListener.class);
        Map<String, String> parameters = Map.of(REGION_FIELD, "us-west-2", LLM_INTERFACE, LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE);

        executor.invokeRemoteServiceStream(PREDICT.name(), null, parameters, "{\"input\": \"x\"}", new ExecutionContext(0), listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        // An argument error keeps its message, as on the http streaming path.
        assertTrue(failure.getValue() instanceof IllegalArgumentException);
        assertEquals(Connector.ACTION_URL_HOST_CHANGED_MESSAGE, failure.getValue().getMessage());
        verify(executor, never()).getHttpClient();
    }
}

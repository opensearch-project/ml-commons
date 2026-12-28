/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.plugin;

import static org.opensearch.ml.common.CommonValue.*;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MULTI_TENANCY_ENABLED;
import static org.opensearch.ml.common.settings.MLCommonsSettings.REMOTE_METADATA_ENDPOINT;
import static org.opensearch.ml.common.settings.MLCommonsSettings.REMOTE_METADATA_GLOBAL_RESOURCE_CACHE_TTL;
import static org.opensearch.ml.common.settings.MLCommonsSettings.REMOTE_METADATA_GLOBAL_TENANT_ID;
import static org.opensearch.ml.common.settings.MLCommonsSettings.REMOTE_METADATA_REGION;
import static org.opensearch.ml.common.settings.MLCommonsSettings.REMOTE_METADATA_SERVICE_NAME;
import static org.opensearch.ml.common.settings.MLCommonsSettings.REMOTE_METADATA_TYPE;
import static org.opensearch.remote.metadata.common.CommonValue.REMOTE_METADATA_ENDPOINT_KEY;
import static org.opensearch.remote.metadata.common.CommonValue.REMOTE_METADATA_GLOBAL_RESOURCE_CACHE_TTL_KEY;
import static org.opensearch.remote.metadata.common.CommonValue.REMOTE_METADATA_GLOBAL_TENANT_ID_KEY;
import static org.opensearch.remote.metadata.common.CommonValue.REMOTE_METADATA_REGION_KEY;
import static org.opensearch.remote.metadata.common.CommonValue.REMOTE_METADATA_SERVICE_NAME_KEY;
import static org.opensearch.remote.metadata.common.CommonValue.REMOTE_METADATA_TYPE_KEY;
import static org.opensearch.remote.metadata.common.CommonValue.TENANT_AWARE_KEY;
import static org.opensearch.remote.metadata.common.CommonValue.TENANT_ID_FIELD_KEY;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.apache.lucene.analysis.Analyzer;
import org.opensearch.action.ActionRequest;
import org.opensearch.cluster.metadata.IndexNameExpressionResolver;
import org.opensearch.cluster.node.DiscoveryNodes;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.common.lifecycle.AbstractLifecycleComponent;
import org.opensearch.common.lifecycle.LifecycleComponent;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.IndexScopedSettings;
import org.opensearch.common.settings.Setting;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.settings.SettingsFilter;
import org.opensearch.common.util.concurrent.OpenSearchExecutors;
import org.opensearch.core.action.ActionResponse;
import org.opensearch.core.common.io.stream.NamedWriteableRegistry;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.env.Environment;
import org.opensearch.env.NodeEnvironment;
import org.opensearch.identity.PluginSubject;
import org.opensearch.index.analysis.AnalyzerProvider;
import org.opensearch.index.analysis.PreBuiltAnalyzerProviderFactory;
import org.opensearch.index.analysis.PreConfiguredTokenizer;
import org.opensearch.index.analysis.TokenizerFactory;
import org.opensearch.indices.SystemIndexDescriptor;
import org.opensearch.indices.analysis.AnalysisModule;
import org.opensearch.indices.analysis.PreBuiltCacheFactory;
import org.opensearch.jobscheduler.spi.JobSchedulerExtension;
import org.opensearch.jobscheduler.spi.ScheduledJobParser;
import org.opensearch.jobscheduler.spi.ScheduledJobRunner;
import org.opensearch.jobscheduler.spi.utils.LockService;
import org.opensearch.ml.action.IndexInsight.GetIndexInsightConfigTransportAction;
import org.opensearch.ml.action.IndexInsight.GetIndexInsightTransportAction;
import org.opensearch.ml.action.IndexInsight.PutIndexInsightConfigTransportAction;
import org.opensearch.ml.action.agenticsearch.AgenticSearchTemplateService;
import org.opensearch.ml.action.agenticsearch.DeleteAgenticSearchTemplateTransportAction;
import org.opensearch.ml.action.agenticsearch.GetAgenticSearchTemplateTransportAction;
import org.opensearch.ml.action.agenticsearch.ListAgenticSearchTemplatesTransportAction;
import org.opensearch.ml.action.agenticsearch.RegisterAgenticSearchTemplateTransportAction;
import org.opensearch.ml.action.agenticsearch.UpdateAgenticSearchTemplateTransportAction;
import org.opensearch.ml.action.agents.DeleteAgentTransportAction;
import org.opensearch.ml.action.agents.GetAgentTransportAction;
import org.opensearch.ml.action.agents.TransportRegisterAgentAction;
import org.opensearch.ml.action.agents.TransportSearchAgentAction;
import org.opensearch.ml.action.agents.UpdateAgentTransportAction;
import org.opensearch.ml.action.batch.TransportBatchIngestionAction;
import org.opensearch.ml.action.config.GetConfigTransportAction;
import org.opensearch.ml.action.connector.DeleteConnectorTransportAction;
import org.opensearch.ml.action.connector.ExecuteConnectorTransportAction;
import org.opensearch.ml.action.connector.GetConnectorTransportAction;
import org.opensearch.ml.action.connector.SearchConnectorTransportAction;
import org.opensearch.ml.action.connector.TransportCreateConnectorAction;
import org.opensearch.ml.action.connector.UpdateConnectorTransportAction;
import org.opensearch.ml.action.contextmanagement.ContextManagementTemplateService;
import org.opensearch.ml.action.contextmanagement.ContextManagerFactory;
import org.opensearch.ml.action.contextmanagement.CreateContextManagementTemplateTransportAction;
import org.opensearch.ml.action.contextmanagement.DeleteContextManagementTemplateTransportAction;
import org.opensearch.ml.action.contextmanagement.GetContextManagementTemplateTransportAction;
import org.opensearch.ml.action.contextmanagement.ListContextManagementTemplatesTransportAction;
import org.opensearch.ml.action.contextmanagement.UpdateContextManagementTemplateTransportAction;
import org.opensearch.ml.action.controller.CreateControllerTransportAction;
import org.opensearch.ml.action.controller.DeleteControllerTransportAction;
import org.opensearch.ml.action.controller.DeployControllerTransportAction;
import org.opensearch.ml.action.controller.GetControllerTransportAction;
import org.opensearch.ml.action.controller.UndeployControllerTransportAction;
import org.opensearch.ml.action.controller.UpdateControllerTransportAction;
import org.opensearch.ml.action.deploy.TransportDeployModelAction;
import org.opensearch.ml.action.deploy.TransportDeployModelOnNodeAction;
import org.opensearch.ml.action.execute.TransportExecuteStreamTaskAction;
import org.opensearch.ml.action.execute.TransportExecuteTaskAction;
import org.opensearch.ml.action.forward.TransportForwardAction;
import org.opensearch.ml.action.handler.MLSearchHandler;
import org.opensearch.ml.action.mcpserver.McpToolsHelper;
import org.opensearch.ml.action.mcpserver.TransportMcpConnectorListToolsAction;
import org.opensearch.ml.action.mcpserver.TransportMcpServerAction;
import org.opensearch.ml.action.mcpserver.TransportMcpToolsListAction;
import org.opensearch.ml.action.mcpserver.TransportMcpToolsRegisterAction;
import org.opensearch.ml.action.mcpserver.TransportMcpToolsRemoveAction;
import org.opensearch.ml.action.mcpserver.TransportMcpToolsUpdateAction;
import org.opensearch.ml.action.memorycontainer.TransportCreateMemoryContainerAction;
import org.opensearch.ml.action.memorycontainer.TransportDeleteMemoryContainerAction;
import org.opensearch.ml.action.memorycontainer.TransportExecuteMemoryRetentionAction;
import org.opensearch.ml.action.memorycontainer.TransportGetMemoryContainerAction;
import org.opensearch.ml.action.memorycontainer.TransportMemoryRetentionDryRunAction;
import org.opensearch.ml.action.memorycontainer.TransportSearchMemoryContainerAction;
import org.opensearch.ml.action.memorycontainer.TransportUpdateMemoryContainerAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportAddMemoriesAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportDeleteMemoriesByQueryAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportDeleteMemoryAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportGetMemoryAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportHybridSearchMemoriesAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportSearchMemoriesAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportSemanticSearchMemoriesAction;
import org.opensearch.ml.action.memorycontainer.memory.TransportUpdateMemoryAction;
import org.opensearch.ml.action.model_group.DeleteModelGroupTransportAction;
import org.opensearch.ml.action.model_group.GetModelGroupTransportAction;
import org.opensearch.ml.action.model_group.SearchModelGroupTransportAction;
import org.opensearch.ml.action.model_group.TransportRegisterModelGroupAction;
import org.opensearch.ml.action.model_group.TransportUpdateModelGroupAction;
import org.opensearch.ml.action.models.DeleteModelTransportAction;
import org.opensearch.ml.action.models.GetModelTransportAction;
import org.opensearch.ml.action.models.SearchModelTransportAction;
import org.opensearch.ml.action.models.UpdateModelTransportAction;
import org.opensearch.ml.action.prediction.TransportPredictionStreamTaskAction;
import org.opensearch.ml.action.prediction.TransportPredictionTaskAction;
import org.opensearch.ml.action.profile.MLProfileAction;
import org.opensearch.ml.action.profile.MLProfileTransportAction;
import org.opensearch.ml.action.register.TransportRegisterModelAction;
import org.opensearch.ml.action.session.TransportCreateSessionAction;
import org.opensearch.ml.action.stats.MLStatsNodesAction;
import org.opensearch.ml.action.stats.MLStatsNodesTransportAction;
import org.opensearch.ml.action.syncup.TransportSyncUpOnNodeAction;
import org.opensearch.ml.action.tasks.CancelBatchJobTransportAction;
import org.opensearch.ml.action.tasks.DeleteTaskTransportAction;
import org.opensearch.ml.action.tasks.GetTaskTransportAction;
import org.opensearch.ml.action.tasks.SearchTaskTransportAction;
import org.opensearch.ml.action.training.TransportTrainingTaskAction;
import org.opensearch.ml.action.trainpredict.TransportTrainAndPredictionTaskAction;
import org.opensearch.ml.action.undeploy.TransportUndeployModelAction;
import org.opensearch.ml.action.undeploy.TransportUndeployModelsAction;
import org.opensearch.ml.action.update_cache.UpdateModelCacheTransportAction;
import org.opensearch.ml.action.upload_chunk.MLModelChunkUploader;
import org.opensearch.ml.action.upload_chunk.TransportRegisterModelMetaAction;
import org.opensearch.ml.action.upload_chunk.TransportUploadModelChunkAction;
import org.opensearch.ml.autoredeploy.MLModelAutoReDeployer;
import org.opensearch.ml.breaker.MLCircuitBreakerService;
import org.opensearch.ml.cluster.DiscoveryNodeHelper;
import org.opensearch.ml.cluster.MLCommonsClusterEventListener;
import org.opensearch.ml.cluster.MLCommonsClusterManagerEventListener;
import org.opensearch.ml.common.CommonValue;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.httpclient.TokenEndpointAddressValidator;
import org.opensearch.ml.common.input.execute.anomalylocalization.AnomalyLocalizationInput;
import org.opensearch.ml.common.input.execute.metricscorrelation.MetricsCorrelationInput;
import org.opensearch.ml.common.input.execute.samplecalculator.LocalSampleCalculatorInput;
import org.opensearch.ml.common.input.parameter.ad.AnomalyDetectionLibSVMParams;
import org.opensearch.ml.common.input.parameter.clustering.KMeansParams;
import org.opensearch.ml.common.input.parameter.clustering.RCFSummarizeParams;
import org.opensearch.ml.common.input.parameter.rcf.BatchRCFParams;
import org.opensearch.ml.common.input.parameter.rcf.FitRCFParams;
import org.opensearch.ml.common.input.parameter.regression.LinearRegressionParams;
import org.opensearch.ml.common.input.parameter.regression.LogisticRegressionParams;
import org.opensearch.ml.common.input.parameter.sample.SampleAlgoParams;
import org.opensearch.ml.common.input.parameter.textembedding.AsymmetricTextEmbeddingParameters;
import org.opensearch.ml.common.memory.Memory;
import org.opensearch.ml.common.model.TextEmbeddingModelConfig;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.spi.MLCommonsExtension;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.common.spi.tools.ToolAnnotation;
import org.opensearch.ml.common.transport.agent.MLAgentDeleteAction;
import org.opensearch.ml.common.transport.agent.MLAgentGetAction;
import org.opensearch.ml.common.transport.agent.MLAgentUpdateAction;
import org.opensearch.ml.common.transport.agent.MLRegisterAgentAction;
import org.opensearch.ml.common.transport.agent.MLSearchAgentAction;
import org.opensearch.ml.common.transport.agenticsearch.MLDeleteAgenticSearchTemplateAction;
import org.opensearch.ml.common.transport.agenticsearch.MLGetAgenticSearchTemplateAction;
import org.opensearch.ml.common.transport.agenticsearch.MLListAgenticSearchTemplatesAction;
import org.opensearch.ml.common.transport.agenticsearch.MLRegisterAgenticSearchTemplateAction;
import org.opensearch.ml.common.transport.agenticsearch.MLUpdateAgenticSearchTemplateAction;
import org.opensearch.ml.common.transport.batch.MLBatchIngestionAction;
import org.opensearch.ml.common.transport.config.MLConfigGetAction;
import org.opensearch.ml.common.transport.connector.MLConnectorDeleteAction;
import org.opensearch.ml.common.transport.connector.MLConnectorGetAction;
import org.opensearch.ml.common.transport.connector.MLConnectorSearchAction;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorAction;
import org.opensearch.ml.common.transport.connector.MLExecuteConnectorAction;
import org.opensearch.ml.common.transport.connector.MLUpdateConnectorAction;
import org.opensearch.ml.common.transport.contextmanagement.MLCreateContextManagementTemplateAction;
import org.opensearch.ml.common.transport.contextmanagement.MLDeleteContextManagementTemplateAction;
import org.opensearch.ml.common.transport.contextmanagement.MLGetContextManagementTemplateAction;
import org.opensearch.ml.common.transport.contextmanagement.MLListContextManagementTemplatesAction;
import org.opensearch.ml.common.transport.contextmanagement.MLUpdateContextManagementTemplateAction;
import org.opensearch.ml.common.transport.controller.MLControllerDeleteAction;
import org.opensearch.ml.common.transport.controller.MLControllerGetAction;
import org.opensearch.ml.common.transport.controller.MLCreateControllerAction;
import org.opensearch.ml.common.transport.controller.MLDeployControllerAction;
import org.opensearch.ml.common.transport.controller.MLUndeployControllerAction;
import org.opensearch.ml.common.transport.controller.MLUpdateControllerAction;
import org.opensearch.ml.common.transport.deploy.MLDeployModelAction;
import org.opensearch.ml.common.transport.deploy.MLDeployModelOnNodeAction;
import org.opensearch.ml.common.transport.execute.MLExecuteStreamTaskAction;
import org.opensearch.ml.common.transport.execute.MLExecuteTaskAction;
import org.opensearch.ml.common.transport.forward.MLForwardAction;
import org.opensearch.ml.common.transport.indexInsight.MLIndexInsightConfigGetAction;
import org.opensearch.ml.common.transport.indexInsight.MLIndexInsightConfigPutAction;
import org.opensearch.ml.common.transport.indexInsight.MLIndexInsightGetAction;
import org.opensearch.ml.common.transport.mcpserver.action.MLMcpConnectorListToolsAction;
import org.opensearch.ml.common.transport.mcpserver.action.MLMcpServerAction;
import org.opensearch.ml.common.transport.mcpserver.action.MLMcpToolsListAction;
import org.opensearch.ml.common.transport.mcpserver.action.MLMcpToolsRegisterAction;
import org.opensearch.ml.common.transport.mcpserver.action.MLMcpToolsRemoveAction;
import org.opensearch.ml.common.transport.mcpserver.action.MLMcpToolsUpdateAction;
import org.opensearch.ml.common.transport.memorycontainer.MLCreateMemoryContainerAction;
import org.opensearch.ml.common.transport.memorycontainer.MLExecuteMemoryRetentionAction;
import org.opensearch.ml.common.transport.memorycontainer.MLMemoryContainerDeleteAction;
import org.opensearch.ml.common.transport.memorycontainer.MLMemoryContainerGetAction;
import org.opensearch.ml.common.transport.memorycontainer.MLMemoryContainerSearchAction;
import org.opensearch.ml.common.transport.memorycontainer.MLMemoryRetentionDryRunAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLAddMemoriesAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLDeleteMemoriesByQueryAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLDeleteMemoryAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLGetMemoryAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLHybridSearchMemoriesAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLSearchMemoriesAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLSemanticSearchMemoriesAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLUpdateMemoryAction;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLUpdateMemoryContainerAction;
import org.opensearch.ml.common.transport.model.MLModelDeleteAction;
import org.opensearch.ml.common.transport.model.MLModelGetAction;
import org.opensearch.ml.common.transport.model.MLModelSearchAction;
import org.opensearch.ml.common.transport.model.MLUpdateModelAction;
import org.opensearch.ml.common.transport.model_group.MLModelGroupDeleteAction;
import org.opensearch.ml.common.transport.model_group.MLModelGroupGetAction;
import org.opensearch.ml.common.transport.model_group.MLModelGroupSearchAction;
import org.opensearch.ml.common.transport.model_group.MLRegisterModelGroupAction;
import org.opensearch.ml.common.transport.model_group.MLUpdateModelGroupAction;
import org.opensearch.ml.common.transport.prediction.MLPredictionStreamTaskAction;
import org.opensearch.ml.common.transport.prediction.MLPredictionTaskAction;
import org.opensearch.ml.common.transport.register.MLRegisterModelAction;
import org.opensearch.ml.common.transport.session.MLCreateSessionAction;
import org.opensearch.ml.common.transport.sync.MLSyncUpAction;
import org.opensearch.ml.common.transport.task.MLCancelBatchJobAction;
import org.opensearch.ml.common.transport.task.MLTaskDeleteAction;
import org.opensearch.ml.common.transport.task.MLTaskGetAction;
import org.opensearch.ml.common.transport.task.MLTaskSearchAction;
import org.opensearch.ml.common.transport.tools.MLGetToolAction;
import org.opensearch.ml.common.transport.tools.MLListToolsAction;
import org.opensearch.ml.common.transport.training.MLTrainingTaskAction;
import org.opensearch.ml.common.transport.trainpredict.MLTrainAndPredictionTaskAction;
import org.opensearch.ml.common.transport.undeploy.MLUndeployModelAction;
import org.opensearch.ml.common.transport.undeploy.MLUndeployModelsAction;
import org.opensearch.ml.common.transport.update_cache.MLUpdateModelCacheAction;
import org.opensearch.ml.common.transport.upload_chunk.MLRegisterModelMetaAction;
import org.opensearch.ml.common.transport.upload_chunk.MLUploadModelChunkAction;
import org.opensearch.ml.common.utils.StringUtils;
import org.opensearch.ml.engine.MLEngine;
import org.opensearch.ml.engine.MLEngineClassLoader;
import org.opensearch.ml.engine.ModelHelper;
import org.opensearch.ml.engine.algorithms.agent.MLAgentExecutor;
import org.opensearch.ml.engine.algorithms.anomalylocalization.AnomalyLocalizerImpl;
import org.opensearch.ml.engine.algorithms.metrics_correlation.MetricsCorrelation;
import org.opensearch.ml.engine.algorithms.remote.McpServerAddressPolicy;
import org.opensearch.ml.engine.algorithms.remote.oauth2.AuthorizationProviderFactory;
import org.opensearch.ml.engine.algorithms.remote.oauth2.OAuth2TokenCache;
import org.opensearch.ml.engine.algorithms.remote.oauth2.OAuth2TokenClient;
import org.opensearch.ml.engine.algorithms.sample.LocalSampleCalculator;
import org.opensearch.ml.engine.algorithms.tool.MLToolExecutor;
import org.opensearch.ml.engine.analysis.DJLUtils;
import org.opensearch.ml.engine.analysis.HFModelAnalyzer;
import org.opensearch.ml.engine.analysis.HFModelAnalyzerProvider;
import org.opensearch.ml.engine.analysis.HFModelTokenizer;
import org.opensearch.ml.engine.analysis.HFModelTokenizerFactory;
import org.opensearch.ml.engine.encryptor.Encryptor;
import org.opensearch.ml.engine.encryptor.EncryptorImpl;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.engine.indices.MLInputDatasetHandler;
import org.opensearch.ml.engine.memory.AgenticConversationMemory;
import org.opensearch.ml.engine.memory.ConversationIndexMemory;
import org.opensearch.ml.engine.memory.MLMemoryManager;
import org.opensearch.ml.engine.memory.RemoteAgenticConversationMemory;
import org.opensearch.ml.engine.tools.AgentTool;
import org.opensearch.ml.engine.tools.ConnectorTool;
import org.opensearch.ml.engine.tools.IndexInsightTool;
import org.opensearch.ml.engine.tools.IndexMappingTool;
import org.opensearch.ml.engine.tools.ListIndexTool;
import org.opensearch.ml.engine.tools.MLModelTool;
import org.opensearch.ml.engine.tools.McpSseTool;
import org.opensearch.ml.engine.tools.McpStreamableHttpTool;
import org.opensearch.ml.engine.tools.QueryPlanningTool;
import org.opensearch.ml.engine.tools.ReadFromScratchPadTool;
import org.opensearch.ml.engine.tools.SearchIndexTool;
import org.opensearch.ml.engine.tools.SearchTemplateFillTool;
import org.opensearch.ml.engine.tools.VisualizationsTool;
import org.opensearch.ml.engine.tools.WriteToScratchPadTool;
import org.opensearch.ml.engine.utils.AgentModelsSearcher;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.ml.jobs.MLJobParameter;
import org.opensearch.ml.jobs.MLJobRunner;
import org.opensearch.ml.jobs.processors.MemoryRetentionJobProcessor;
import org.opensearch.ml.memory.ConversationalMemoryHandler;
import org.opensearch.ml.memory.action.conversation.CreateConversationAction;
import org.opensearch.ml.memory.action.conversation.CreateConversationTransportAction;
import org.opensearch.ml.memory.action.conversation.CreateInteractionAction;
import org.opensearch.ml.memory.action.conversation.CreateInteractionTransportAction;
import org.opensearch.ml.memory.action.conversation.DeleteConversationAction;
import org.opensearch.ml.memory.action.conversation.DeleteConversationTransportAction;
import org.opensearch.ml.memory.action.conversation.GetConversationAction;
import org.opensearch.ml.memory.action.conversation.GetConversationTransportAction;
import org.opensearch.ml.memory.action.conversation.GetConversationsAction;
import org.opensearch.ml.memory.action.conversation.GetConversationsTransportAction;
import org.opensearch.ml.memory.action.conversation.GetInteractionAction;
import org.opensearch.ml.memory.action.conversation.GetInteractionTransportAction;
import org.opensearch.ml.memory.action.conversation.GetInteractionsAction;
import org.opensearch.ml.memory.action.conversation.GetInteractionsTransportAction;
import org.opensearch.ml.memory.action.conversation.GetTracesAction;
import org.opensearch.ml.memory.action.conversation.GetTracesTransportAction;
import org.opensearch.ml.memory.action.conversation.SearchConversationsAction;
import org.opensearch.ml.memory.action.conversation.SearchConversationsTransportAction;
import org.opensearch.ml.memory.action.conversation.SearchInteractionsAction;
import org.opensearch.ml.memory.action.conversation.SearchInteractionsTransportAction;
import org.opensearch.ml.memory.action.conversation.UpdateConversationAction;
import org.opensearch.ml.memory.action.conversation.UpdateConversationTransportAction;
import org.opensearch.ml.memory.action.conversation.UpdateInteractionAction;
import org.opensearch.ml.memory.action.conversation.UpdateInteractionTransportAction;
import org.opensearch.ml.memory.index.ConversationMetaIndex;
import org.opensearch.ml.memory.index.OpenSearchConversationalMemoryHandler;
import org.opensearch.ml.model.MLModelCacheHelper;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.plugin.grpc.ClientAdapter;
import org.opensearch.ml.plugin.grpc.ModelManagerAdapter;
import org.opensearch.ml.plugin.grpc.UserContextProviderAdapter;
import org.opensearch.ml.processor.MLInferenceIngestProcessor;
import org.opensearch.ml.processor.MLInferenceSearchRequestProcessor;
import org.opensearch.ml.processor.MLInferenceSearchResponseProcessor;
import org.opensearch.ml.rest.RestMLAddMemoriesAction;
import org.opensearch.ml.rest.RestMLCancelBatchJobAction;
import org.opensearch.ml.rest.RestMLCreateConnectorAction;
import org.opensearch.ml.rest.RestMLCreateContextManagementTemplateAction;
import org.opensearch.ml.rest.RestMLCreateControllerAction;
import org.opensearch.ml.rest.RestMLCreateMemoryContainerAction;
import org.opensearch.ml.rest.RestMLCreateSessionAction;
import org.opensearch.ml.rest.RestMLDeleteAgentAction;
import org.opensearch.ml.rest.RestMLDeleteAgenticSearchTemplateAction;
import org.opensearch.ml.rest.RestMLDeleteConnectorAction;
import org.opensearch.ml.rest.RestMLDeleteContextManagementTemplateAction;
import org.opensearch.ml.rest.RestMLDeleteControllerAction;
import org.opensearch.ml.rest.RestMLDeleteMemoriesByQueryAction;
import org.opensearch.ml.rest.RestMLDeleteMemoryAction;
import org.opensearch.ml.rest.RestMLDeleteMemoryContainerAction;
import org.opensearch.ml.rest.RestMLDeleteModelAction;
import org.opensearch.ml.rest.RestMLDeleteModelGroupAction;
import org.opensearch.ml.rest.RestMLDeleteTaskAction;
import org.opensearch.ml.rest.RestMLDeployModelAction;
import org.opensearch.ml.rest.RestMLExecuteAction;
import org.opensearch.ml.rest.RestMLExecuteMemoryRetentionAction;
import org.opensearch.ml.rest.RestMLExecuteStreamAction;
import org.opensearch.ml.rest.RestMLGetAgentAction;
import org.opensearch.ml.rest.RestMLGetAgenticSearchTemplateAction;
import org.opensearch.ml.rest.RestMLGetConfigAction;
import org.opensearch.ml.rest.RestMLGetConnectorAction;
import org.opensearch.ml.rest.RestMLGetContextManagementTemplateAction;
import org.opensearch.ml.rest.RestMLGetControllerAction;
import org.opensearch.ml.rest.RestMLGetIndexInsightAction;
import org.opensearch.ml.rest.RestMLGetIndexInsightConfigAction;
import org.opensearch.ml.rest.RestMLGetMemoryAction;
import org.opensearch.ml.rest.RestMLGetMemoryContainerAction;
import org.opensearch.ml.rest.RestMLGetModelAction;
import org.opensearch.ml.rest.RestMLGetModelGroupAction;
import org.opensearch.ml.rest.RestMLGetTaskAction;
import org.opensearch.ml.rest.RestMLGetToolAction;
import org.opensearch.ml.rest.RestMLHybridSearchMemoriesAction;
import org.opensearch.ml.rest.RestMLListAgenticSearchTemplatesAction;
import org.opensearch.ml.rest.RestMLListContextManagementTemplatesAction;
import org.opensearch.ml.rest.RestMLListToolsAction;
import org.opensearch.ml.rest.RestMLMemoryRetentionDryRunAction;
import org.opensearch.ml.rest.RestMLPredictionAction;
import org.opensearch.ml.rest.RestMLPredictionStreamAction;
import org.opensearch.ml.rest.RestMLProfileAction;
import org.opensearch.ml.rest.RestMLPutIndexInsightConfigAction;
import org.opensearch.ml.rest.RestMLRegisterAgentAction;
import org.opensearch.ml.rest.RestMLRegisterAgenticSearchTemplateAction;
import org.opensearch.ml.rest.RestMLRegisterModelAction;
import org.opensearch.ml.rest.RestMLRegisterModelGroupAction;
import org.opensearch.ml.rest.RestMLRegisterModelMetaAction;
import org.opensearch.ml.rest.RestMLSearchAgentAction;
import org.opensearch.ml.rest.RestMLSearchConnectorAction;
import org.opensearch.ml.rest.RestMLSearchMemoriesAction;
import org.opensearch.ml.rest.RestMLSearchMemoryContainerAction;
import org.opensearch.ml.rest.RestMLSearchModelAction;
import org.opensearch.ml.rest.RestMLSearchModelGroupAction;
import org.opensearch.ml.rest.RestMLSearchTaskAction;
import org.opensearch.ml.rest.RestMLSemanticSearchMemoriesAction;
import org.opensearch.ml.rest.RestMLStatsAction;
import org.opensearch.ml.rest.RestMLTrainAndPredictAction;
import org.opensearch.ml.rest.RestMLTrainingAction;
import org.opensearch.ml.rest.RestMLUndeployModelAction;
import org.opensearch.ml.rest.RestMLUpdateAgentAction;
import org.opensearch.ml.rest.RestMLUpdateAgenticSearchTemplateAction;
import org.opensearch.ml.rest.RestMLUpdateConnectorAction;
import org.opensearch.ml.rest.RestMLUpdateContextManagementTemplateAction;
import org.opensearch.ml.rest.RestMLUpdateControllerAction;
import org.opensearch.ml.rest.RestMLUpdateMemoryAction;
import org.opensearch.ml.rest.RestMLUpdateMemoryContainerAction;
import org.opensearch.ml.rest.RestMLUpdateModelAction;
import org.opensearch.ml.rest.RestMLUpdateModelGroupAction;
import org.opensearch.ml.rest.RestMLUploadModelChunkAction;
import org.opensearch.ml.rest.RestMemoryCreateConversationAction;
import org.opensearch.ml.rest.RestMemoryCreateInteractionAction;
import org.opensearch.ml.rest.RestMemoryDeleteConversationAction;
import org.opensearch.ml.rest.RestMemoryGetConversationAction;
import org.opensearch.ml.rest.RestMemoryGetConversationsAction;
import org.opensearch.ml.rest.RestMemoryGetInteractionAction;
import org.opensearch.ml.rest.RestMemoryGetInteractionsAction;
import org.opensearch.ml.rest.RestMemoryGetTracesAction;
import org.opensearch.ml.rest.RestMemorySearchConversationsAction;
import org.opensearch.ml.rest.RestMemorySearchInteractionsAction;
import org.opensearch.ml.rest.RestMemoryUpdateConversationAction;
import org.opensearch.ml.rest.RestMemoryUpdateInteractionAction;
import org.opensearch.ml.rest.mcpserver.RestMLMcpConnectorListToolsAction;
import org.opensearch.ml.rest.mcpserver.RestMLMcpToolsListAction;
import org.opensearch.ml.rest.mcpserver.RestMLMcpToolsRegisterAction;
import org.opensearch.ml.rest.mcpserver.RestMLMcpToolsRemoveAction;
import org.opensearch.ml.rest.mcpserver.RestMLMcpToolsUpdateAction;
import org.opensearch.ml.rest.mcpserver.RestMcpServerAction;
import org.opensearch.ml.rest.mcpserver.ToolFactoryWrapper;
import org.opensearch.ml.searchext.MLInferenceRequestParametersExtBuilder;
import org.opensearch.ml.stats.MLClusterLevelStat;
import org.opensearch.ml.stats.MLNodeLevelStat;
import org.opensearch.ml.stats.MLStat;
import org.opensearch.ml.stats.MLStats;
import org.opensearch.ml.stats.otel.counters.MLAdoptionMetricsCounter;
import org.opensearch.ml.stats.otel.counters.MLOperationalMetricsCounter;
import org.opensearch.ml.stats.suppliers.CounterSupplier;
import org.opensearch.ml.stats.suppliers.IndexStatusSupplier;
import org.opensearch.ml.task.MLExecuteTaskRunner;
import org.opensearch.ml.task.MLPredictTaskRunner;
import org.opensearch.ml.task.MLTaskDispatcher;
import org.opensearch.ml.task.MLTaskManager;
import org.opensearch.ml.task.MLTrainAndPredictTaskRunner;
import org.opensearch.ml.task.MLTrainingTaskRunner;
import org.opensearch.ml.tools.GetToolTransportAction;
import org.opensearch.ml.tools.ListToolsTransportAction;
import org.opensearch.ml.utils.IndexUtils;
import org.opensearch.monitor.jvm.JvmService;
import org.opensearch.monitor.os.OsService;
import org.opensearch.plugins.ActionPlugin;
import org.opensearch.plugins.AnalysisPlugin;
import org.opensearch.plugins.ExtensiblePlugin;
import org.opensearch.plugins.IdentityAwarePlugin;
import org.opensearch.plugins.IngestPlugin;
import org.opensearch.plugins.Plugin;
import org.opensearch.plugins.SearchPipelinePlugin;
import org.opensearch.plugins.SearchPlugin;
import org.opensearch.plugins.SystemIndexPlugin;
import org.opensearch.plugins.TelemetryAwarePlugin;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.repositories.RepositoriesService;
import org.opensearch.rest.RestController;
import org.opensearch.rest.RestHandler;
import org.opensearch.script.ScriptService;
import org.opensearch.search.pipeline.Processor;
import org.opensearch.search.pipeline.SearchRequestProcessor;
import org.opensearch.search.pipeline.SearchResponseProcessor;
import org.opensearch.searchpipelines.questionanswering.generative.GenerativeQAProcessorConstants;
import org.opensearch.searchpipelines.questionanswering.generative.GenerativeQARequestProcessor;
import org.opensearch.searchpipelines.questionanswering.generative.GenerativeQAResponseProcessor;
import org.opensearch.searchpipelines.questionanswering.generative.ext.GenerativeQAParamExtBuilder;
import org.opensearch.telemetry.metrics.MetricsRegistry;
import org.opensearch.telemetry.tracing.Tracer;
import org.opensearch.threadpool.ExecutorBuilder;
import org.opensearch.threadpool.FixedExecutorBuilder;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;
import org.opensearch.watcher.ResourceWatcherService;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableList;

import lombok.SneakyThrows;
import lombok.extern.log4j.Log4j2;

@Log4j2
public class MachineLearningPlugin extends Plugin
    implements
        ActionPlugin,
        AnalysisPlugin,
        SearchPlugin,
        SearchPipelinePlugin,
        ExtensiblePlugin,
        IngestPlugin,
        SystemIndexPlugin,
        TelemetryAwarePlugin,
        JobSchedulerExtension,
        IdentityAwarePlugin {
    public static final String ML_THREAD_POOL_PREFIX = "thread_pool.ml_commons.";
    public static final String GENERAL_THREAD_POOL = "opensearch_ml_general";
    public static final String SDK_CLIENT_THREAD_POOL = "opensearch_ml_sdkclient";
    public static final String EXECUTE_THREAD_POOL = "opensearch_ml_execute";
    public static final String STREAM_EXECUTE_THREAD_POOL = "opensearch_ml_execute_stream";
    public static final String TRAIN_THREAD_POOL = "opensearch_ml_train";
    public static final String PREDICT_THREAD_POOL = "opensearch_ml_predict";
    public static final String STREAM_PREDICT_THREAD_POOL = "opensearch_ml_predict_stream";
    public static final String REMOTE_PREDICT_THREAD_POOL = "opensearch_ml_predict_remote";
    public static final String INGEST_THREAD_POOL = "opensearch_ml_ingest";
    public static final String REGISTER_THREAD_POOL = "opensearch_ml_register";
    public static final String DEPLOY_THREAD_POOL = "opensearch_ml_deploy";
    public static final String AGENTIC_MEMORY_THREAD_POOL = "opensearch_ml_agentic_memory";
    public static final String ML_BASE_URI = "/_plugins/_ml";

    public static final String ML_COMMONS_JOBS_TYPE = "opensearch_ml_commons_jobs";

    private MLStats mlStats;
    private MLModelCacheHelper modelCacheHelper;
    private MLTaskManager mlTaskManager;
    private MLModelManager mlModelManager;
    private MLIndicesHandler mlIndicesHandler;
    private MLInputDatasetHandler mlInputDatasetHandler;
    private MLTrainingTaskRunner mlTrainingTaskRunner;
    private MLPredictTaskRunner mlPredictTaskRunner;
    private MLTrainAndPredictTaskRunner mlTrainAndPredictTaskRunner;
    private MLExecuteTaskRunner mlExecuteTaskRunner;
    private IndexUtils indexUtils;
    private ModelHelper modelHelper;
    private DiscoveryNodeHelper nodeHelper;
    private AgentModelsSearcher agentModelsSearcher;

    private MLModelChunkUploader mlModelChunkUploader;
    private MLEngine mlEngine;

    private Client client;
    @VisibleForTesting
    PluginClient pluginClient;
    private ClusterService clusterService;
    private ThreadPool threadPool;
    private Set<String> indicesToListen;

    public static final String ML_ROLE_NAME = "ml";
    private NamedXContentRegistry xContentRegistry;

    private ModelAccessControlHelper modelAccessControlHelper;

    private ConnectorAccessControlHelper connectorAccessControlHelper;

    private MLFeatureEnabledSetting mlFeatureEnabledSetting;

    private ConversationalMemoryHandler cmHandler;

    private volatile boolean ragSearchPipelineEnabled;

    @VisibleForTesting
    Map<String, Tool.Factory> externalToolFactories;
    private Map<String, Tool.Factory> toolFactories;
    private ScriptService scriptService;
    private Encryptor encryptor;
    private McpToolsHelper mcpToolsHelper;

    public MachineLearningPlugin() {}

    @Override
    public List<ActionHandler<? extends ActionRequest, ? extends ActionResponse>> getActions() {
        return ImmutableList
            .of(
                new ActionHandler<>(MLStatsNodesAction.INSTANCE, MLStatsNodesTransportAction.class),
                new ActionHandler<>(MLExecuteTaskAction.INSTANCE, TransportExecuteTaskAction.class),
                new ActionHandler<>(MLExecuteStreamTaskAction.INSTANCE, TransportExecuteStreamTaskAction.class),
                new ActionHandler<>(MLPredictionTaskAction.INSTANCE, TransportPredictionTaskAction.class),
                new ActionHandler<>(MLPredictionStreamTaskAction.INSTANCE, TransportPredictionStreamTaskAction.class),
                new ActionHandler<>(MLTrainingTaskAction.INSTANCE, TransportTrainingTaskAction.class),
                new ActionHandler<>(MLTrainAndPredictionTaskAction.INSTANCE, TransportTrainAndPredictionTaskAction.class),
                new ActionHandler<>(MLModelGetAction.INSTANCE, GetModelTransportAction.class),
                new ActionHandler<>(MLModelDeleteAction.INSTANCE, DeleteModelTransportAction.class),
                new ActionHandler<>(MLModelSearchAction.INSTANCE, SearchModelTransportAction.class),
                new ActionHandler<>(MLTaskGetAction.INSTANCE, GetTaskTransportAction.class),
                new ActionHandler<>(MLTaskDeleteAction.INSTANCE, DeleteTaskTransportAction.class),
                new ActionHandler<>(MLTaskSearchAction.INSTANCE, SearchTaskTransportAction.class),
                new ActionHandler<>(MLProfileAction.INSTANCE, MLProfileTransportAction.class),
                new ActionHandler<>(MLRegisterModelAction.INSTANCE, TransportRegisterModelAction.class),
                new ActionHandler<>(MLDeployModelAction.INSTANCE, TransportDeployModelAction.class),
                new ActionHandler<>(MLDeployModelOnNodeAction.INSTANCE, TransportDeployModelOnNodeAction.class),
                new ActionHandler<>(MLUndeployModelAction.INSTANCE, TransportUndeployModelAction.class),
                new ActionHandler<>(MLUndeployModelsAction.INSTANCE, TransportUndeployModelsAction.class),
                new ActionHandler<>(MLRegisterModelMetaAction.INSTANCE, TransportRegisterModelMetaAction.class),
                new ActionHandler<>(MLUploadModelChunkAction.INSTANCE, TransportUploadModelChunkAction.class),
                new ActionHandler<>(MLUpdateModelAction.INSTANCE, UpdateModelTransportAction.class),
                new ActionHandler<>(MLUpdateModelCacheAction.INSTANCE, UpdateModelCacheTransportAction.class),
                new ActionHandler<>(MLForwardAction.INSTANCE, TransportForwardAction.class),
                new ActionHandler<>(MLSyncUpAction.INSTANCE, TransportSyncUpOnNodeAction.class),
                new ActionHandler<>(MLRegisterModelGroupAction.INSTANCE, TransportRegisterModelGroupAction.class),
                new ActionHandler<>(MLUpdateModelGroupAction.INSTANCE, TransportUpdateModelGroupAction.class),
                new ActionHandler<>(MLModelGroupGetAction.INSTANCE, GetModelGroupTransportAction.class),
                new ActionHandler<>(MLModelGroupSearchAction.INSTANCE, SearchModelGroupTransportAction.class),
                new ActionHandler<>(MLModelGroupDeleteAction.INSTANCE, DeleteModelGroupTransportAction.class),
                new ActionHandler<>(MLCreateConnectorAction.INSTANCE, TransportCreateConnectorAction.class),
                new ActionHandler<>(MLExecuteConnectorAction.INSTANCE, ExecuteConnectorTransportAction.class),
                new ActionHandler<>(MLConnectorGetAction.INSTANCE, GetConnectorTransportAction.class),
                new ActionHandler<>(MLMcpConnectorListToolsAction.INSTANCE, TransportMcpConnectorListToolsAction.class),
                new ActionHandler<>(MLIndexInsightGetAction.INSTANCE, GetIndexInsightTransportAction.class),
                new ActionHandler<>(MLIndexInsightConfigGetAction.INSTANCE, GetIndexInsightConfigTransportAction.class),
                new ActionHandler<>(MLIndexInsightConfigPutAction.INSTANCE, PutIndexInsightConfigTransportAction.class),
                new ActionHandler<>(MLConnectorDeleteAction.INSTANCE, DeleteConnectorTransportAction.class),
                new ActionHandler<>(MLConnectorSearchAction.INSTANCE, SearchConnectorTransportAction.class),
                new ActionHandler<>(CreateConversationAction.INSTANCE, CreateConversationTransportAction.class),
                new ActionHandler<>(GetConversationsAction.INSTANCE, GetConversationsTransportAction.class),
                new ActionHandler<>(CreateInteractionAction.INSTANCE, CreateInteractionTransportAction.class),
                new ActionHandler<>(GetInteractionsAction.INSTANCE, GetInteractionsTransportAction.class),
                new ActionHandler<>(DeleteConversationAction.INSTANCE, DeleteConversationTransportAction.class),
                new ActionHandler<>(MLUpdateConnectorAction.INSTANCE, UpdateConnectorTransportAction.class),
                new ActionHandler<>(MLCreateMemoryContainerAction.INSTANCE, TransportCreateMemoryContainerAction.class),
                new ActionHandler<>(MLCreateSessionAction.INSTANCE, TransportCreateSessionAction.class),
                new ActionHandler<>(MLUpdateMemoryContainerAction.INSTANCE, TransportUpdateMemoryContainerAction.class),
                new ActionHandler<>(MLMemoryContainerGetAction.INSTANCE, TransportGetMemoryContainerAction.class),
                new ActionHandler<>(MLMemoryRetentionDryRunAction.INSTANCE, TransportMemoryRetentionDryRunAction.class),
                new ActionHandler<>(MLExecuteMemoryRetentionAction.INSTANCE, TransportExecuteMemoryRetentionAction.class),
                new ActionHandler<>(MLMemoryContainerSearchAction.INSTANCE, TransportSearchMemoryContainerAction.class),
                new ActionHandler<>(MLMemoryContainerDeleteAction.INSTANCE, TransportDeleteMemoryContainerAction.class),
                new ActionHandler<>(MLAddMemoriesAction.INSTANCE, TransportAddMemoriesAction.class),
                new ActionHandler<>(MLSearchMemoriesAction.INSTANCE, TransportSearchMemoriesAction.class),
                new ActionHandler<>(MLSemanticSearchMemoriesAction.INSTANCE, TransportSemanticSearchMemoriesAction.class),
                new ActionHandler<>(MLHybridSearchMemoriesAction.INSTANCE, TransportHybridSearchMemoriesAction.class),
                new ActionHandler<>(MLDeleteMemoryAction.INSTANCE, TransportDeleteMemoryAction.class),
                new ActionHandler<>(MLDeleteMemoriesByQueryAction.INSTANCE, TransportDeleteMemoriesByQueryAction.class),
                new ActionHandler<>(MLUpdateMemoryAction.INSTANCE, TransportUpdateMemoryAction.class),
                new ActionHandler<>(MLGetMemoryAction.INSTANCE, TransportGetMemoryAction.class),
                new ActionHandler<>(MLRegisterAgentAction.INSTANCE, TransportRegisterAgentAction.class),
                new ActionHandler<>(MLSearchAgentAction.INSTANCE, TransportSearchAgentAction.class),
                new ActionHandler<>(SearchInteractionsAction.INSTANCE, SearchInteractionsTransportAction.class),
                new ActionHandler<>(SearchConversationsAction.INSTANCE, SearchConversationsTransportAction.class),
                new ActionHandler<>(GetConversationAction.INSTANCE, GetConversationTransportAction.class),
                new ActionHandler<>(GetInteractionAction.INSTANCE, GetInteractionTransportAction.class),
                new ActionHandler<>(MLCreateControllerAction.INSTANCE, CreateControllerTransportAction.class),
                new ActionHandler<>(MLControllerGetAction.INSTANCE, GetControllerTransportAction.class),
                new ActionHandler<>(MLDeployControllerAction.INSTANCE, DeployControllerTransportAction.class),
                new ActionHandler<>(MLUpdateControllerAction.INSTANCE, UpdateControllerTransportAction.class),
                new ActionHandler<>(MLControllerDeleteAction.INSTANCE, DeleteControllerTransportAction.class),
                new ActionHandler<>(MLUndeployControllerAction.INSTANCE, UndeployControllerTransportAction.class),
                new ActionHandler<>(MLAgentGetAction.INSTANCE, GetAgentTransportAction.class),
                new ActionHandler<>(MLAgentDeleteAction.INSTANCE, DeleteAgentTransportAction.class),
                new ActionHandler<>(MLAgentUpdateAction.INSTANCE, UpdateAgentTransportAction.class),
                new ActionHandler<>(UpdateConversationAction.INSTANCE, UpdateConversationTransportAction.class),
                new ActionHandler<>(UpdateInteractionAction.INSTANCE, UpdateInteractionTransportAction.class),
                new ActionHandler<>(GetTracesAction.INSTANCE, GetTracesTransportAction.class),
                new ActionHandler<>(MLListToolsAction.INSTANCE, ListToolsTransportAction.class),
                new ActionHandler<>(MLGetToolAction.INSTANCE, GetToolTransportAction.class),
                new ActionHandler<>(MLConfigGetAction.INSTANCE, GetConfigTransportAction.class),
                new ActionHandler<>(MLBatchIngestionAction.INSTANCE, TransportBatchIngestionAction.class),
                new ActionHandler<>(MLCancelBatchJobAction.INSTANCE, CancelBatchJobTransportAction.class),
                new ActionHandler<>(MLMcpToolsRegisterAction.INSTANCE, TransportMcpToolsRegisterAction.class),
                new ActionHandler<>(MLMcpToolsRemoveAction.INSTANCE, TransportMcpToolsRemoveAction.class),
                new ActionHandler<>(MLMcpToolsListAction.INSTANCE, TransportMcpToolsListAction.class),
                new ActionHandler<>(MLMcpToolsUpdateAction.INSTANCE, TransportMcpToolsUpdateAction.class),
                new ActionHandler<>(MLMcpServerAction.INSTANCE, TransportMcpServerAction.class),
                new ActionHandler<>(MLCreateContextManagementTemplateAction.INSTANCE, CreateContextManagementTemplateTransportAction.class),
                new ActionHandler<>(MLUpdateContextManagementTemplateAction.INSTANCE, UpdateContextManagementTemplateTransportAction.class),
                new ActionHandler<>(MLGetContextManagementTemplateAction.INSTANCE, GetContextManagementTemplateTransportAction.class),
                new ActionHandler<>(MLListContextManagementTemplatesAction.INSTANCE, ListContextManagementTemplatesTransportAction.class),
                new ActionHandler<>(MLDeleteContextManagementTemplateAction.INSTANCE, DeleteContextManagementTemplateTransportAction.class),
                new ActionHandler<>(MLRegisterAgenticSearchTemplateAction.INSTANCE, RegisterAgenticSearchTemplateTransportAction.class),
                new ActionHandler<>(MLGetAgenticSearchTemplateAction.INSTANCE, GetAgenticSearchTemplateTransportAction.class),
                new ActionHandler<>(MLUpdateAgenticSearchTemplateAction.INSTANCE, UpdateAgenticSearchTemplateTransportAction.class),
                new ActionHandler<>(MLListAgenticSearchTemplatesAction.INSTANCE, ListAgenticSearchTemplatesTransportAction.class),
                new ActionHandler<>(MLDeleteAgenticSearchTemplateAction.INSTANCE, DeleteAgenticSearchTemplateTransportAction.class)
            );
    }

    @SneakyThrows
    @Override
    public Collection<Object> createComponents(
        Client client,
        ClusterService clusterService,
        ThreadPool threadPool,
        ResourceWatcherService resourceWatcherService,
        ScriptService scriptService,
        NamedXContentRegistry xContentRegistry,
        Environment environment,
        NodeEnvironment nodeEnvironment,
        NamedWriteableRegistry namedWriteableRegistry,
        IndexNameExpressionResolver indexNameExpressionResolver,
        Supplier<RepositoriesService> repositoriesServiceSupplier,
        Tracer tracer,
        MetricsRegistry metricsRegistry
    ) {
        this.indexUtils = new IndexUtils(client, clusterService);
        this.client = client;
        this.pluginClient = new PluginClient(client);
        this.threadPool = threadPool;
        this.clusterService = clusterService;
        this.xContentRegistry = xContentRegistry;
        this.scriptService = scriptService;
        Settings settings = environment.settings();
        Path dataPath = environment.dataFiles()[0];

        mlFeatureEnabledSetting = new MLFeatureEnabledSetting(clusterService, settings);

        StringUtils.setMLFeatureEnabledSetting(mlFeatureEnabledSetting);

        mlIndicesHandler = new MLIndicesHandler(clusterService, client, mlFeatureEnabledSetting);

        SdkClient sdkClient = SdkClientFactory
            .createSdkClient(
                client,
                xContentRegistry,
                // Here we assume remote metadata client is only used with tenant awareness.
                // This may change in the future allowing more options for this map
                ML_COMMONS_MULTI_TENANCY_ENABLED.get(settings)
                    ? Map
                        .ofEntries(
                            Map.entry(REMOTE_METADATA_TYPE_KEY, REMOTE_METADATA_TYPE.get(settings)),
                            Map.entry(REMOTE_METADATA_ENDPOINT_KEY, REMOTE_METADATA_ENDPOINT.get(settings)),
                            Map.entry(REMOTE_METADATA_REGION_KEY, REMOTE_METADATA_REGION.get(settings)),
                            Map.entry(REMOTE_METADATA_SERVICE_NAME_KEY, REMOTE_METADATA_SERVICE_NAME.get(settings)),
                            Map.entry(TENANT_AWARE_KEY, "true"),
                            Map.entry(TENANT_ID_FIELD_KEY, TENANT_ID_FIELD),
                            Map.entry(REMOTE_METADATA_GLOBAL_TENANT_ID_KEY, REMOTE_METADATA_GLOBAL_TENANT_ID.get(settings)),
                            Map
                                .entry(
                                    REMOTE_METADATA_GLOBAL_RESOURCE_CACHE_TTL_KEY,
                                    REMOTE_METADATA_GLOBAL_RESOURCE_CACHE_TTL.get(settings)
                                )
                        )
                    : Collections.emptyMap(),
                // For node client / local cluster it won't use this thread pool
                // but we haven't update the ddbclient to async for which we are keeping it like this
                // todo: need to update this when ddbclient async is going to be implemented.
                client.threadPool().executor(ThreadPool.Names.GENERIC)
            );

        EncryptorImpl encryptorImpl = new EncryptorImpl(clusterService, client, sdkClient, mlIndicesHandler);
        // Drop cached master keys when .plugins-ml-config is replaced (e.g. restored from a snapshot).
        clusterService.addListener(encryptorImpl);
        encryptor = encryptorImpl;

        mlEngine = new MLEngine(dataPath, encryptor);
        nodeHelper = new DiscoveryNodeHelper(clusterService, settings);
        modelCacheHelper = new MLModelCacheHelper(clusterService, settings);
        cmHandler = new OpenSearchConversationalMemoryHandler(client, clusterService);
        DJLUtils.setMlEngine(mlEngine);

        JvmService jvmService = new JvmService(environment.settings());
        OsService osService = new OsService(environment.settings());
        MLCircuitBreakerService mlCircuitBreakerService = new MLCircuitBreakerService(jvmService, osService, settings, clusterService)
            .init(dataPath);

        Map<Enum, MLStat<?>> stats = new ConcurrentHashMap<>();
        // cluster level stats
        stats.put(MLClusterLevelStat.ML_MODEL_INDEX_STATUS, new MLStat<>(true, new IndexStatusSupplier(indexUtils, ML_MODEL_INDEX)));
        stats
            .put(MLClusterLevelStat.ML_CONNECTOR_INDEX_STATUS, new MLStat<>(true, new IndexStatusSupplier(indexUtils, ML_CONNECTOR_INDEX)));
        stats.put(MLClusterLevelStat.ML_CONFIG_INDEX_STATUS, new MLStat<>(true, new IndexStatusSupplier(indexUtils, ML_CONFIG_INDEX)));
        stats.put(MLClusterLevelStat.ML_TASK_INDEX_STATUS, new MLStat<>(true, new IndexStatusSupplier(indexUtils, ML_TASK_INDEX)));
        stats
            .put(
                MLClusterLevelStat.ML_CONTROLLER_INDEX_STATUS,
                new MLStat<>(true, new IndexStatusSupplier(indexUtils, ML_CONTROLLER_INDEX))
            );
        stats.put(MLClusterLevelStat.ML_MODEL_COUNT, new MLStat<>(true, new CounterSupplier()));
        stats.put(MLClusterLevelStat.ML_CONNECTOR_COUNT, new MLStat<>(true, new CounterSupplier()));
        // node level stats
        stats.put(MLNodeLevelStat.ML_EXECUTING_TASK_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_REQUEST_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_FAILURE_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_DEPLOYED_MODEL_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_CIRCUIT_BREAKER_TRIGGER_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_OAUTH2_TOKEN_REQUEST_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_OAUTH2_TOKEN_FAILURE_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_OAUTH2_TOKEN_CACHE_HIT_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_OAUTH2_UNAUTHORIZED_RESPONSE_COUNT, new MLStat<>(false, new CounterSupplier()));
        this.mlStats = new MLStats(stats);

        mlTaskManager = new MLTaskManager(client, sdkClient, threadPool, mlIndicesHandler);
        mlFeatureEnabledSetting.addListener(mlTaskManager);
        modelHelper = new ModelHelper(mlEngine);

        mlInputDatasetHandler = new MLInputDatasetHandler(client);
        modelAccessControlHelper = new ModelAccessControlHelper(clusterService, settings);
        connectorAccessControlHelper = new ConnectorAccessControlHelper(clusterService, settings);

        mlModelManager = new MLModelManager(
            clusterService,
            scriptService,
            client,
            sdkClient,
            threadPool,
            xContentRegistry,
            modelHelper,
            settings,
            mlStats,
            mlCircuitBreakerService,
            mlIndicesHandler,
            mlTaskManager,
            modelCacheHelper,
            mlEngine,
            nodeHelper,
            mlFeatureEnabledSetting
        );

        // MCP connectors build their clients in the agent code, which has no settings of its own.
        McpServerAddressPolicy.setValidatorSupplier(mlModelManager::connectorAddressValidator);

        OAuth2TokenCache oauth2TokenCache = new OAuth2TokenCache(
            clusterService.getClusterSettings(),
            mlFeatureEnabledSetting,
            stat -> incrementOAuth2Stat(mlStats, stat),
            System::nanoTime
        );
        threadPool
            .scheduleWithFixedDelay(
                oauth2TokenCache::removeExpired,
                OAuth2TokenCache.EXPIRED_ENTRY_SWEEP_INTERVAL,
                ThreadPool.Names.GENERIC
            );
        OAuth2TokenClient oauth2TokenClient = OAuth2TokenClient
            .create(
                new TokenEndpointAddressValidator(
                    mlModelManager::connectorAddressValidator,
                    TokenEndpointAddressValidator.clusterPorts(settings)
                ),
                threadPool,
                mlFeatureEnabledSetting::getOAuth2TokenCacheMaxSeconds
            );
        AuthorizationProviderFactory authorizationProviderFactory = new AuthorizationProviderFactory(
            oauth2TokenCache,
            oauth2TokenClient,
            mlFeatureEnabledSetting
        );
        mlModelManager.setAuthorizationProviderFactory(authorizationProviderFactory);

        mlModelChunkUploader = new MLModelChunkUploader(mlIndicesHandler, client, xContentRegistry, modelAccessControlHelper);

        MLTaskDispatcher mlTaskDispatcher = new MLTaskDispatcher(clusterService, client, settings, nodeHelper);
        mlTrainingTaskRunner = new MLTrainingTaskRunner(
            threadPool,
            clusterService,
            client,
            mlTaskManager,
            mlStats,
            mlIndicesHandler,
            mlInputDatasetHandler,
            mlTaskDispatcher,
            mlCircuitBreakerService,
            nodeHelper,
            mlEngine
        );
        mlPredictTaskRunner = new MLPredictTaskRunner(
            threadPool,
            clusterService,
            client,
            mlTaskManager,
            mlStats,
            mlInputDatasetHandler,
            mlTaskDispatcher,
            mlCircuitBreakerService,
            xContentRegistry,
            mlModelManager,
            nodeHelper,
            mlEngine,
            settings
        );
        mlTrainAndPredictTaskRunner = new MLTrainAndPredictTaskRunner(
            threadPool,
            clusterService,
            client,
            mlTaskManager,
            mlStats,
            mlInputDatasetHandler,
            mlTaskDispatcher,
            mlCircuitBreakerService,
            nodeHelper,
            mlEngine
        );
        // Create context management services
        ContextManagementTemplateService contextManagementTemplateService = new ContextManagementTemplateService(
            mlIndicesHandler,
            client,
            clusterService
        );
        ContextManagerFactory contextManagerFactory = new ContextManagerFactory(
            new org.opensearch.ml.common.contextmanager.ActivationRuleFactory(),
            client
        );
        // Agentic-search template param-schema service (register/derive/validate + CRUD).
        AgenticSearchTemplateService agenticSearchTemplateService = new AgenticSearchTemplateService(
            mlIndicesHandler,
            client,
            clusterService,
            scriptService,
            xContentRegistry
        );

        mlExecuteTaskRunner = new MLExecuteTaskRunner(
            threadPool,
            clusterService,
            client,
            mlTaskManager,
            mlStats,
            mlInputDatasetHandler,
            mlTaskDispatcher,
            mlCircuitBreakerService,
            nodeHelper,
            mlEngine,
            contextManagementTemplateService,
            contextManagerFactory
        );

        // Register thread-safe ML objects here.
        LocalSampleCalculator localSampleCalculator = new LocalSampleCalculator(client, settings);

        toolFactories = new HashMap<>();

        MLModelTool.Factory.getInstance().init(client);
        IndexInsightTool.Factory.getInstance().init(client);
        McpSseTool.Factory.getInstance().init();
        McpStreamableHttpTool.Factory.getInstance().init();
        AgentTool.Factory.getInstance().init(client);
        ListIndexTool.Factory.getInstance().init(client, clusterService);
        IndexMappingTool.Factory.getInstance().init(client);
        SearchIndexTool.Factory.getInstance().init(client, xContentRegistry);
        VisualizationsTool.Factory.getInstance().init(client);
        ConnectorTool.Factory.getInstance().init(client);
        QueryPlanningTool.Factory.getInstance().init(client);
        SearchTemplateFillTool.Factory.getInstance().init(client, agenticSearchTemplateService, mlFeatureEnabledSetting);
        WriteToScratchPadTool.Factory.getInstance().init();
        ReadFromScratchPadTool.Factory.getInstance().init();

        toolFactories.put(MLModelTool.TYPE, MLModelTool.Factory.getInstance());
        toolFactories.put(IndexInsightTool.TYPE, IndexInsightTool.Factory.getInstance());
        toolFactories.put(McpSseTool.TYPE, McpSseTool.Factory.getInstance());
        toolFactories.put(McpStreamableHttpTool.TYPE, McpStreamableHttpTool.Factory.getInstance());
        toolFactories.put(AgentTool.TYPE, AgentTool.Factory.getInstance());
        toolFactories.put(ListIndexTool.TYPE, ListIndexTool.Factory.getInstance());
        toolFactories.put(IndexMappingTool.TYPE, IndexMappingTool.Factory.getInstance());
        toolFactories.put(SearchIndexTool.TYPE, SearchIndexTool.Factory.getInstance());
        toolFactories.put(VisualizationsTool.TYPE, VisualizationsTool.Factory.getInstance());
        toolFactories.put(ConnectorTool.TYPE, ConnectorTool.Factory.getInstance());
        toolFactories.put(QueryPlanningTool.TYPE, QueryPlanningTool.Factory.getInstance());
        toolFactories.put(SearchTemplateFillTool.TYPE, SearchTemplateFillTool.Factory.getInstance());
        toolFactories.put(WriteToScratchPadTool.TYPE, WriteToScratchPadTool.Factory.getInstance());
        toolFactories.put(ReadFromScratchPadTool.TYPE, ReadFromScratchPadTool.Factory.getInstance());
        if (externalToolFactories != null) {
            toolFactories.putAll(externalToolFactories);
        }

        ToolFactoryWrapper toolFactoryWrapper = new ToolFactoryWrapper(toolFactories);

        agentModelsSearcher = new AgentModelsSearcher(toolFactories);

        MLMemoryManager memoryManager = new MLMemoryManager(client, clusterService, new ConversationMetaIndex(client, clusterService));
        Map<String, Memory.Factory> memoryFactoryMap = new HashMap<>();
        ConversationIndexMemory.Factory conversationIndexMemoryFactory = new ConversationIndexMemory.Factory();
        conversationIndexMemoryFactory.init(client, mlIndicesHandler, memoryManager);
        memoryFactoryMap.put(ConversationIndexMemory.TYPE, conversationIndexMemoryFactory);

        AgenticConversationMemory.Factory agenticConversationMemoryFactory = new AgenticConversationMemory.Factory();
        agenticConversationMemoryFactory.init(client);
        memoryFactoryMap.put(AgenticConversationMemory.TYPE, agenticConversationMemoryFactory);

        RemoteAgenticConversationMemory.Factory remoteAgenticConversationMemoryFactory = new RemoteAgenticConversationMemory.Factory();
        remoteAgenticConversationMemoryFactory
            .init(scriptService, clusterService, client, xContentRegistry, mlFeatureEnabledSetting, authorizationProviderFactory);
        memoryFactoryMap.put(RemoteAgenticConversationMemory.TYPE, remoteAgenticConversationMemoryFactory);

        MLAgentExecutor agentExecutor = new MLAgentExecutor(
            client,
            sdkClient,
            settings,
            clusterService,
            xContentRegistry,
            toolFactories,
            memoryFactoryMap,
            mlFeatureEnabledSetting,
            encryptor
        );
        MLEngineClassLoader.register(FunctionName.LOCAL_SAMPLE_CALCULATOR, localSampleCalculator);
        MLEngineClassLoader.register(FunctionName.AGENT, agentExecutor);

        AnomalyLocalizerImpl anomalyLocalizer = new AnomalyLocalizerImpl(client, settings, clusterService, indexNameExpressionResolver);
        MLEngineClassLoader.register(FunctionName.ANOMALY_LOCALIZATION, anomalyLocalizer);

        MetricsCorrelation metricsCorrelation = new MetricsCorrelation(client, settings, clusterService);
        MLEngineClassLoader.register(FunctionName.METRICS_CORRELATION, metricsCorrelation);

        MLToolExecutor toolExecutor = new MLToolExecutor(client, sdkClient, settings, clusterService, xContentRegistry, toolFactories);
        MLEngineClassLoader.register(FunctionName.TOOL, toolExecutor);

        MLSearchHandler mlSearchHandler = new MLSearchHandler(
            client,
            xContentRegistry,
            modelAccessControlHelper,
            clusterService,
            mlFeatureEnabledSetting
        );
        MLModelAutoReDeployer mlModelAutoRedeployer = new MLModelAutoReDeployer(
            clusterService,
            client,
            settings,
            mlModelManager,
            mlTaskManager,
            new MLModelAutoReDeployer.SearchRequestBuilderFactory()
        );
        MLCommonsClusterEventListener mlCommonsClusterEventListener = new MLCommonsClusterEventListener(
            clusterService,
            mlModelManager,
            mlTaskManager,
            modelCacheHelper,
            mlModelAutoRedeployer,
            client,
            mlFeatureEnabledSetting
        );
        MLCommonsClusterManagerEventListener clusterManagerEventListener = new MLCommonsClusterManagerEventListener(
            clusterService,
            client,
            sdkClient,
            settings,
            threadPool,
            nodeHelper,
            mlIndicesHandler,
            encryptor,
            mlModelAutoRedeployer,
            mlFeatureEnabledSetting
        );

        MLJobRunner
            .getInstance()
            .initialize(clusterService, threadPool, client, sdkClient, connectorAccessControlHelper, mlFeatureEnabledSetting);

        if (mlFeatureEnabledSetting.isMetricCollectionEnabled()) {
            MLOperationalMetricsCounter.initialize(clusterService.getClusterName().toString(), metricsRegistry, mlFeatureEnabledSetting);
            MLAdoptionMetricsCounter.initialize(clusterService.getClusterName().toString(), metricsRegistry, mlFeatureEnabledSetting);
        }

        mcpToolsHelper = new McpToolsHelper(client, toolFactoryWrapper);

        // Initialize gRPC service factory only if transport-grpc module is available
        try {
            Class.forName("org.opensearch.transport.grpc.spi.GrpcServiceFactory");
            org.opensearch.ml.grpc.MLGrpcServiceFactory
                .initialize(
                    new ModelManagerAdapter(mlModelManager),
                    mlFeatureEnabledSetting,
                    new ClientAdapter(client),
                    new UserContextProviderAdapter(client)
                );
        } catch (ClassNotFoundException e) {
            log.info("transport-grpc module not installed, gRPC streaming disabled");
        }

        return ImmutableList
            .of(
                encryptor,
                mlEngine,
                nodeHelper,
                modelCacheHelper,
                mlStats,
                mlTaskManager,
                mlModelManager,
                agentModelsSearcher,
                mlIndicesHandler,
                mlInputDatasetHandler,
                mlTrainingTaskRunner,
                mlPredictTaskRunner,
                mlTrainAndPredictTaskRunner,
                mlExecuteTaskRunner,
                modelAccessControlHelper,
                connectorAccessControlHelper,
                mlFeatureEnabledSetting,
                mlSearchHandler,
                mlTaskDispatcher,
                mlModelChunkUploader,
                modelHelper,
                mlCommonsClusterEventListener,
                clusterManagerEventListener,
                mlCircuitBreakerService,
                mlModelAutoRedeployer,
                cmHandler,
                sdkClient,
                toolFactoryWrapper,
                mcpToolsHelper,
                agenticSearchTemplateService,
                pluginClient,
                authorizationProviderFactory
            );
    }

    /**
     * Gives the plugin's client the subject that core assigns after {@code createComponents}.
     *
     * @param pluginSubject the plugin's system subject
     */
    @Override
    public void assignSubject(PluginSubject pluginSubject) {
        pluginClient.setSubject(pluginSubject);
    }

    /** Counts an event of the node's OAuth2 token cache in its node-level stat. */
    static void incrementOAuth2Stat(MLStats mlStats, OAuth2TokenCache.Stat stat) {
        MLNodeLevelStat nodeLevelStat = switch (stat) {
            case TOKEN_REQUEST -> MLNodeLevelStat.ML_OAUTH2_TOKEN_REQUEST_COUNT;
            case TOKEN_FAILURE -> MLNodeLevelStat.ML_OAUTH2_TOKEN_FAILURE_COUNT;
            case CACHE_HIT -> MLNodeLevelStat.ML_OAUTH2_TOKEN_CACHE_HIT_COUNT;
            case UNAUTHORIZED_RESPONSE -> MLNodeLevelStat.ML_OAUTH2_UNAUTHORIZED_RESPONSE_COUNT;
        };
        mlStats.getStat(nodeLevelStat).increment();
    }

    @Override
    public List<RestHandler> getRestHandlers(
        Settings settings,
        RestController restController,
        ClusterSettings clusterSettings,
        IndexScopedSettings indexScopedSettings,
        SettingsFilter settingsFilter,
        IndexNameExpressionResolver indexNameExpressionResolver,
        Supplier<DiscoveryNodes> nodesInCluster
    ) {
        RestMLStatsAction restMLStatsAction = new RestMLStatsAction(mlStats, clusterService, indexUtils, xContentRegistry);
        RestMLTrainingAction restMLTrainingAction = new RestMLTrainingAction();
        RestMLTrainAndPredictAction restMLTrainAndPredictAction = new RestMLTrainAndPredictAction();
        RestMLPredictionAction restMLPredictionAction = new RestMLPredictionAction(mlModelManager, mlFeatureEnabledSetting);
        RestMLPredictionStreamAction restMLPredictionStreamAction = new RestMLPredictionStreamAction(
            mlModelManager,
            mlFeatureEnabledSetting,
            clusterService
        );
        RestMLExecuteAction restMLExecuteAction = new RestMLExecuteAction(mlFeatureEnabledSetting);
        RestMLExecuteStreamAction restMlExecuteStreamAction = new RestMLExecuteStreamAction(
            mlModelManager,
            mlFeatureEnabledSetting,
            clusterService
        );
        RestMLGetModelAction restMLGetModelAction = new RestMLGetModelAction(mlFeatureEnabledSetting);
        RestMLDeleteModelAction restMLDeleteModelAction = new RestMLDeleteModelAction(mlFeatureEnabledSetting);
        RestMLSearchModelAction restMLSearchModelAction = new RestMLSearchModelAction(mlFeatureEnabledSetting);
        RestMLGetTaskAction restMLGetTaskAction = new RestMLGetTaskAction(mlFeatureEnabledSetting);
        RestMLDeleteTaskAction restMLDeleteTaskAction = new RestMLDeleteTaskAction(mlFeatureEnabledSetting);
        RestMLSearchTaskAction restMLSearchTaskAction = new RestMLSearchTaskAction(mlFeatureEnabledSetting);
        RestMLProfileAction restMLProfileAction = new RestMLProfileAction(clusterService);
        RestMLRegisterModelAction restMLRegisterModelAction = new RestMLRegisterModelAction(
            clusterService,
            settings,
            mlFeatureEnabledSetting
        );
        RestMLRegisterAgentAction restMLRegisterAgentAction = new RestMLRegisterAgentAction(mlFeatureEnabledSetting);
        RestMLDeployModelAction restMLDeployModelAction = new RestMLDeployModelAction(mlFeatureEnabledSetting);
        RestMLUndeployModelAction restMLUndeployModelAction = new RestMLUndeployModelAction(
            clusterService,
            settings,
            mlFeatureEnabledSetting
        );
        RestMLRegisterModelMetaAction restMLRegisterModelMetaAction = new RestMLRegisterModelMetaAction(clusterService, settings);
        RestMLUploadModelChunkAction restMLUploadModelChunkAction = new RestMLUploadModelChunkAction(clusterService, settings);
        RestMLRegisterModelGroupAction restMLCreateModelGroupAction = new RestMLRegisterModelGroupAction(mlFeatureEnabledSetting);
        RestMLUpdateModelGroupAction restMLUpdateModelGroupAction = new RestMLUpdateModelGroupAction(mlFeatureEnabledSetting);
        RestMLGetModelGroupAction restMLGetModelGroupAction = new RestMLGetModelGroupAction(mlFeatureEnabledSetting);
        RestMLSearchModelGroupAction restMLSearchModelGroupAction = new RestMLSearchModelGroupAction(mlFeatureEnabledSetting);
        RestMLUpdateModelAction restMLUpdateModelAction = new RestMLUpdateModelAction(mlFeatureEnabledSetting);
        RestMLDeleteModelGroupAction restMLDeleteModelGroupAction = new RestMLDeleteModelGroupAction(mlFeatureEnabledSetting);
        RestMLCreateConnectorAction restMLCreateConnectorAction = new RestMLCreateConnectorAction(mlFeatureEnabledSetting);
        RestMLGetConnectorAction restMLGetConnectorAction = new RestMLGetConnectorAction(clusterService, settings, mlFeatureEnabledSetting);
        RestMLMcpConnectorListToolsAction restMLMcpConnectorListToolsAction = new RestMLMcpConnectorListToolsAction(
            mlFeatureEnabledSetting
        );
        RestMLGetIndexInsightAction restMLGetIndexInsightAction = new RestMLGetIndexInsightAction(mlFeatureEnabledSetting);
        RestMLPutIndexInsightConfigAction restMLPutIndexInsightConfigAction = new RestMLPutIndexInsightConfigAction(
            mlFeatureEnabledSetting
        );
        RestMLGetIndexInsightConfigAction restMLGetIndexInsightConfigAction = new RestMLGetIndexInsightConfigAction(
            mlFeatureEnabledSetting
        );
        RestMLDeleteConnectorAction restMLDeleteConnectorAction = new RestMLDeleteConnectorAction(mlFeatureEnabledSetting);
        RestMLSearchConnectorAction restMLSearchConnectorAction = new RestMLSearchConnectorAction(mlFeatureEnabledSetting);
        RestMemoryCreateConversationAction restCreateConversationAction = new RestMemoryCreateConversationAction();
        RestMemoryGetConversationsAction restListConversationsAction = new RestMemoryGetConversationsAction();
        RestMemoryCreateInteractionAction restCreateInteractionAction = new RestMemoryCreateInteractionAction();
        RestMemoryGetInteractionsAction restListInteractionsAction = new RestMemoryGetInteractionsAction();
        RestMemoryDeleteConversationAction restDeleteConversationAction = new RestMemoryDeleteConversationAction();
        RestMLUpdateConnectorAction restMLUpdateConnectorAction = new RestMLUpdateConnectorAction(mlFeatureEnabledSetting);
        RestMLCreateMemoryContainerAction restMLCreateMemoryContainerAction = new RestMLCreateMemoryContainerAction(
            mlFeatureEnabledSetting
        );
        RestMLCreateSessionAction restMLCreateSessionAction = new RestMLCreateSessionAction(mlFeatureEnabledSetting);
        RestMLUpdateMemoryContainerAction restMLUpdateMemoryContainerAction = new RestMLUpdateMemoryContainerAction(
            mlFeatureEnabledSetting
        );
        RestMLGetMemoryContainerAction restMLGetMemoryContainerAction = new RestMLGetMemoryContainerAction(mlFeatureEnabledSetting);
        RestMLMemoryRetentionDryRunAction restMLMemoryRetentionDryRunAction = new RestMLMemoryRetentionDryRunAction(
            mlFeatureEnabledSetting
        );
        RestMLExecuteMemoryRetentionAction restMLExecuteMemoryRetentionAction = new RestMLExecuteMemoryRetentionAction(
            mlFeatureEnabledSetting
        );
        RestMLSearchMemoryContainerAction restMLSearchMemoryContainerAction = new RestMLSearchMemoryContainerAction(
            mlFeatureEnabledSetting
        );
        RestMLAddMemoriesAction restMLAddMemoriesAction = new RestMLAddMemoriesAction(mlFeatureEnabledSetting);
        RestMLSearchMemoriesAction restMLSearchMemoriesAction = new RestMLSearchMemoriesAction(mlFeatureEnabledSetting);
        RestMLSemanticSearchMemoriesAction restMLSemanticSearchMemoriesAction = new RestMLSemanticSearchMemoriesAction(
            mlFeatureEnabledSetting
        );
        RestMLHybridSearchMemoriesAction restMLHybridSearchMemoriesAction = new RestMLHybridSearchMemoriesAction(mlFeatureEnabledSetting);
        RestMLDeleteMemoryAction restMLDeleteMemoryAction = new RestMLDeleteMemoryAction(mlFeatureEnabledSetting);
        RestMLDeleteMemoriesByQueryAction restMLDeleteMemoriesByQueryAction = new RestMLDeleteMemoriesByQueryAction(
            mlFeatureEnabledSetting
        );
        RestMLUpdateMemoryAction restMLUpdateMemoryAction = new RestMLUpdateMemoryAction(mlFeatureEnabledSetting);
        RestMLDeleteMemoryContainerAction restMLDeleteMemoryContainerAction = new RestMLDeleteMemoryContainerAction(
            mlFeatureEnabledSetting
        );
        RestMemorySearchConversationsAction restSearchConversationsAction = new RestMemorySearchConversationsAction(
            mlFeatureEnabledSetting
        );
        RestMLGetMemoryAction restMLGetMemoryAction = new RestMLGetMemoryAction(mlFeatureEnabledSetting);
        RestMemorySearchInteractionsAction restSearchInteractionsAction = new RestMemorySearchInteractionsAction();
        RestMemoryGetConversationAction restGetConversationAction = new RestMemoryGetConversationAction();
        RestMemoryGetInteractionAction restGetInteractionAction = new RestMemoryGetInteractionAction();
        RestMLCreateControllerAction restMLCreateControllerAction = new RestMLCreateControllerAction(mlFeatureEnabledSetting);
        RestMLGetControllerAction restMLGetControllerAction = new RestMLGetControllerAction(mlFeatureEnabledSetting);
        RestMLUpdateControllerAction restMLUpdateControllerAction = new RestMLUpdateControllerAction(mlFeatureEnabledSetting);
        RestMLDeleteControllerAction restMLDeleteControllerAction = new RestMLDeleteControllerAction(mlFeatureEnabledSetting);
        RestMLGetAgentAction restMLGetAgentAction = new RestMLGetAgentAction(mlFeatureEnabledSetting);
        RestMLDeleteAgentAction restMLDeleteAgentAction = new RestMLDeleteAgentAction(mlFeatureEnabledSetting);
        RestMLUpdateAgentAction restMLUpdateAgentAction = new RestMLUpdateAgentAction(mlFeatureEnabledSetting);
        RestMemoryUpdateConversationAction restMemoryUpdateConversationAction = new RestMemoryUpdateConversationAction();
        RestMemoryUpdateInteractionAction restMemoryUpdateInteractionAction = new RestMemoryUpdateInteractionAction();
        RestMemoryGetTracesAction restMemoryGetTracesAction = new RestMemoryGetTracesAction();
        RestMLSearchAgentAction restMLSearchAgentAction = new RestMLSearchAgentAction(mlFeatureEnabledSetting);
        RestMLListToolsAction restMLListToolsAction = new RestMLListToolsAction(toolFactories);
        RestMLGetToolAction restMLGetToolAction = new RestMLGetToolAction(toolFactories);
        RestMLGetConfigAction restMLGetConfigAction = new RestMLGetConfigAction(mlFeatureEnabledSetting);
        RestMLCancelBatchJobAction restMLCancelBatchJobAction = new RestMLCancelBatchJobAction();
        RestMcpServerAction restMcpServerAction = new RestMcpServerAction(mlFeatureEnabledSetting);
        RestMLMcpToolsRegisterAction restMLRegisterMcpToolsAction = new RestMLMcpToolsRegisterAction(
            toolFactories,
            clusterService,
            mlFeatureEnabledSetting
        );
        RestMLMcpToolsRemoveAction restMLRemoveMcpToolsAction = new RestMLMcpToolsRemoveAction(clusterService, mlFeatureEnabledSetting);
        RestMLMcpToolsListAction restMLListMcpToolsAction = new RestMLMcpToolsListAction(mlFeatureEnabledSetting);
        RestMLMcpToolsUpdateAction restMLMcpToolsUpdateAction = new RestMLMcpToolsUpdateAction(clusterService, mlFeatureEnabledSetting);
        RestMLCreateContextManagementTemplateAction restMLCreateContextManagementTemplateAction =
            new RestMLCreateContextManagementTemplateAction(mlFeatureEnabledSetting);
        RestMLUpdateContextManagementTemplateAction restMLUpdateContextManagementTemplateAction =
            new RestMLUpdateContextManagementTemplateAction(mlFeatureEnabledSetting);
        RestMLGetContextManagementTemplateAction restMLGetContextManagementTemplateAction = new RestMLGetContextManagementTemplateAction(
            mlFeatureEnabledSetting
        );
        RestMLListContextManagementTemplatesAction restMLListContextManagementTemplatesAction =
            new RestMLListContextManagementTemplatesAction(mlFeatureEnabledSetting);
        RestMLDeleteContextManagementTemplateAction restMLDeleteContextManagementTemplateAction =
            new RestMLDeleteContextManagementTemplateAction(mlFeatureEnabledSetting);
        RestMLRegisterAgenticSearchTemplateAction restMLRegisterAgenticSearchTemplateAction = new RestMLRegisterAgenticSearchTemplateAction(
            mlFeatureEnabledSetting
        );
        RestMLGetAgenticSearchTemplateAction restMLGetAgenticSearchTemplateAction = new RestMLGetAgenticSearchTemplateAction(
            mlFeatureEnabledSetting
        );
        RestMLUpdateAgenticSearchTemplateAction restMLUpdateAgenticSearchTemplateAction = new RestMLUpdateAgenticSearchTemplateAction(
            mlFeatureEnabledSetting
        );
        RestMLListAgenticSearchTemplatesAction restMLListAgenticSearchTemplatesAction = new RestMLListAgenticSearchTemplatesAction(
            mlFeatureEnabledSetting
        );
        RestMLDeleteAgenticSearchTemplateAction restMLDeleteAgenticSearchTemplateAction = new RestMLDeleteAgenticSearchTemplateAction(
            mlFeatureEnabledSetting
        );
        return ImmutableList
            .of(
                restMLStatsAction,
                restMLTrainingAction,
                restMLPredictionAction,
                restMLPredictionStreamAction,
                restMLExecuteAction,
                restMlExecuteStreamAction,
                restMLTrainAndPredictAction,
                restMLGetModelAction,
                restMLDeleteModelAction,
                restMLSearchModelAction,
                restMLUpdateModelAction,
                restMLGetTaskAction,
                restMLDeleteTaskAction,
                restMLSearchTaskAction,
                restMLProfileAction,
                restMLRegisterModelAction,
                restMLRegisterAgentAction,
                restMLDeployModelAction,
                restMLUndeployModelAction,
                restMLRegisterModelMetaAction,
                restMLUploadModelChunkAction,
                restMLCreateModelGroupAction,
                restMLUpdateModelGroupAction,
                restMLGetModelGroupAction,
                restMLSearchModelGroupAction,
                restMLDeleteModelGroupAction,
                restMLCreateConnectorAction,
                restMLGetConnectorAction,
                restMLMcpConnectorListToolsAction,
                restMLGetIndexInsightAction,
                restMLDeleteConnectorAction,
                restMLSearchConnectorAction,
                restCreateConversationAction,
                restListConversationsAction,
                restCreateInteractionAction,
                restListInteractionsAction,
                restDeleteConversationAction,
                restMLUpdateConnectorAction,
                restMLCreateMemoryContainerAction,
                restMLCreateSessionAction,
                restMLUpdateMemoryContainerAction,
                restMLGetMemoryContainerAction,
                restMLMemoryRetentionDryRunAction,
                restMLExecuteMemoryRetentionAction,
                restMLSearchMemoryContainerAction,
                restMLDeleteMemoryContainerAction,
                restMLAddMemoriesAction,
                restMLSearchMemoriesAction,
                restMLSemanticSearchMemoriesAction,
                restMLHybridSearchMemoriesAction,
                restMLDeleteMemoryAction,
                restMLDeleteMemoriesByQueryAction,
                restMLUpdateMemoryAction,
                restMLGetMemoryAction,
                restSearchConversationsAction,
                restSearchInteractionsAction,
                restGetConversationAction,
                restGetInteractionAction,
                restMLCreateControllerAction,
                restMLGetControllerAction,
                restMLUpdateControllerAction,
                restMLDeleteControllerAction,
                restMLGetAgentAction,
                restMLDeleteAgentAction,
                restMLUpdateAgentAction,
                restMemoryUpdateConversationAction,
                restMemoryUpdateInteractionAction,
                restMemoryGetTracesAction,
                restMLSearchAgentAction,
                restMLListToolsAction,
                restMLGetToolAction,
                restMLGetConfigAction,
                restMLCancelBatchJobAction,
                restMcpServerAction,
                restMLRegisterMcpToolsAction,
                restMLRemoveMcpToolsAction,
                restMLListMcpToolsAction,
                restMLMcpToolsUpdateAction,
                restMLPutIndexInsightConfigAction,
                restMLGetIndexInsightConfigAction,
                restMLCreateContextManagementTemplateAction,
                restMLUpdateContextManagementTemplateAction,
                restMLGetContextManagementTemplateAction,
                restMLListContextManagementTemplatesAction,
                restMLDeleteContextManagementTemplateAction,
                restMLRegisterAgenticSearchTemplateAction,
                restMLGetAgenticSearchTemplateAction,
                restMLUpdateAgenticSearchTemplateAction,
                restMLListAgenticSearchTemplatesAction,
                restMLDeleteAgenticSearchTemplateAction
            );
    }

    @Override
    public List<ExecutorBuilder<?>> getExecutorBuilders(Settings settings) {
        FixedExecutorBuilder generalThreadPool = new FixedExecutorBuilder(
            settings,
            GENERAL_THREAD_POOL,
            Math.max(1, OpenSearchExecutors.allocatedProcessors(settings) - 1),
            100,
            ML_THREAD_POOL_PREFIX + GENERAL_THREAD_POOL,
            false
        );

        FixedExecutorBuilder sdkClientThreadPool = new FixedExecutorBuilder(
            settings,
            SDK_CLIENT_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 4,
            10000,
            ML_THREAD_POOL_PREFIX + SDK_CLIENT_THREAD_POOL,
            false
        );

        FixedExecutorBuilder registerModelThreadPool = new FixedExecutorBuilder(
            settings,
            REGISTER_THREAD_POOL,
            Math.max(4, OpenSearchExecutors.allocatedProcessors(settings) - 1),
            10,
            ML_THREAD_POOL_PREFIX + REGISTER_THREAD_POOL,
            false
        );
        FixedExecutorBuilder deployModelThreadPool = new FixedExecutorBuilder(
            settings,
            DEPLOY_THREAD_POOL,
            Math.max(4, OpenSearchExecutors.allocatedProcessors(settings) - 1),
            10,
            ML_THREAD_POOL_PREFIX + DEPLOY_THREAD_POOL,
            false
        );
        FixedExecutorBuilder executeThreadPool = new FixedExecutorBuilder(
            settings,
            EXECUTE_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 4,
            10000,
            ML_THREAD_POOL_PREFIX + EXECUTE_THREAD_POOL,
            false
        );
        FixedExecutorBuilder trainThreadPool = new FixedExecutorBuilder(
            settings,
            TRAIN_THREAD_POOL,
            Math.max(1, OpenSearchExecutors.allocatedProcessors(settings) - 1),
            10,
            ML_THREAD_POOL_PREFIX + TRAIN_THREAD_POOL,
            false
        );
        FixedExecutorBuilder predictThreadPool = new FixedExecutorBuilder(
            settings,
            PREDICT_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 2,
            10000,
            ML_THREAD_POOL_PREFIX + PREDICT_THREAD_POOL,
            false
        );
        FixedExecutorBuilder remotePredictThreadPool = new FixedExecutorBuilder(
            settings,
            REMOTE_PREDICT_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 4,
            10000,
            ML_THREAD_POOL_PREFIX + REMOTE_PREDICT_THREAD_POOL,
            false
        );
        FixedExecutorBuilder batchIngestThreadPool = new FixedExecutorBuilder(
            settings,
            INGEST_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 4,
            30,
            ML_THREAD_POOL_PREFIX + INGEST_THREAD_POOL,
            false
        );
        FixedExecutorBuilder streamPredictThreadPool = new FixedExecutorBuilder(
            settings,
            STREAM_PREDICT_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 4,
            10000,
            ML_THREAD_POOL_PREFIX + STREAM_PREDICT_THREAD_POOL,
            false
        );
        FixedExecutorBuilder streamExecuteThreadPool = new FixedExecutorBuilder(
            settings,
            STREAM_EXECUTE_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 10,
            1000000,
            ML_THREAD_POOL_PREFIX + STREAM_EXECUTE_THREAD_POOL,
            false
        );

        FixedExecutorBuilder agenticMemoryThreadPool = new FixedExecutorBuilder(
            settings,
            AGENTIC_MEMORY_THREAD_POOL,
            OpenSearchExecutors.allocatedProcessors(settings) * 4,
            10000,
            ML_THREAD_POOL_PREFIX + AGENTIC_MEMORY_THREAD_POOL,
            false
        );

        return ImmutableList
            .of(
                generalThreadPool,
                registerModelThreadPool,
                deployModelThreadPool,
                executeThreadPool,
                trainThreadPool,
                predictThreadPool,
                remotePredictThreadPool,
                batchIngestThreadPool,
                sdkClientThreadPool,
                streamPredictThreadPool,
                streamExecuteThreadPool,
                agenticMemoryThreadPool
            );
    }

    @Override
    public List<NamedXContentRegistry.Entry> getNamedXContent() {
        return ImmutableList
            .of(
                KMeansParams.XCONTENT_REGISTRY,
                LinearRegressionParams.XCONTENT_REGISTRY,
                AnomalyDetectionLibSVMParams.XCONTENT_REGISTRY,
                SampleAlgoParams.XCONTENT_REGISTRY,
                FitRCFParams.XCONTENT_REGISTRY,
                BatchRCFParams.XCONTENT_REGISTRY,
                LocalSampleCalculatorInput.XCONTENT_REGISTRY,
                MetricsCorrelationInput.XCONTENT_REGISTRY,
                AnomalyLocalizationInput.XCONTENT_REGISTRY_ENTRY,
                RCFSummarizeParams.XCONTENT_REGISTRY,
                LogisticRegressionParams.XCONTENT_REGISTRY,
                TextEmbeddingModelConfig.XCONTENT_REGISTRY,
                AsymmetricTextEmbeddingParameters.XCONTENT_REGISTRY,
                AsymmetricTextEmbeddingParameters.XCONTENT_REGISTRY_SPARSE_ENCODING,
                AsymmetricTextEmbeddingParameters.XCONTENT_REGISTRY_SPARSE_TOKENIZE
            );
    }

    @Override
    public List<Setting<?>> getSettings() {
        List<Setting<?>> settings = ImmutableList
            .of(
                MLCommonsSettings.ML_COMMONS_TASK_DISPATCH_POLICY,
                MLCommonsSettings.ML_COMMONS_MAX_MODELS_PER_NODE,
                MLCommonsSettings.ML_COMMONS_ONLY_RUN_ON_ML_NODE,
                MLCommonsSettings.ML_COMMONS_SYNC_UP_JOB_INTERVAL_IN_SECONDS,
                MLCommonsSettings.ML_COMMONS_ML_TASK_TIMEOUT_IN_SECONDS,
                MLCommonsSettings.ML_COMMONS_MONITORING_REQUEST_COUNT,
                MLCommonsSettings.ML_COMMONS_MAX_REGISTER_MODEL_TASKS_PER_NODE,
                MLCommonsSettings.ML_COMMONS_MAX_ML_TASK_PER_NODE,
                MLCommonsSettings.ML_COMMONS_MAX_DEPLOY_MODEL_TASKS_PER_NODE,
                MLCommonsSettings.ML_COMMONS_TRUSTED_URL_REGEX,
                MLCommonsSettings.ML_COMMONS_NATIVE_MEM_THRESHOLD,
                MLCommonsSettings.ML_COMMONS_DISK_FREE_SPACE_THRESHOLD,
                MLCommonsSettings.ML_COMMONS_JVM_HEAP_MEM_THRESHOLD,
                MLCommonsSettings.ML_COMMONS_DYNAMIC_BATCHING_MEMORY_FRACTION,
                MLCommonsSettings.ML_COMMONS_DYNAMIC_BATCHING_MEMORY_MIN,
                MLCommonsSettings.ML_COMMONS_DYNAMIC_BATCHING_MEMORY_MAX,
                MLCommonsSettings.ML_COMMONS_EXCLUDE_NODE_NAMES,
                MLCommonsSettings.ML_COMMONS_ALLOW_CUSTOM_DEPLOYMENT_PLAN,
                MLCommonsSettings.ML_COMMONS_ENABLE_INHOUSE_PYTHON_MODEL,
                MLCommonsSettings.ML_COMMONS_MODEL_AUTO_REDEPLOY_ENABLE,
                MLCommonsSettings.ML_COMMONS_MODEL_AUTO_REDEPLOY_LIFETIME_RETRY_TIMES,
                MLCommonsSettings.ML_COMMONS_MODEL_AUTO_REDEPLOY_SUCCESS_RATIO,
                MLCommonsSettings.ML_COMMONS_ALLOW_MODEL_URL,
                MLCommonsSettings.ML_COMMONS_ALLOW_LOCAL_FILE_UPLOAD,
                MLCommonsSettings.ML_COMMONS_MODEL_ACCESS_CONTROL_ENABLED,
                MLCommonsSettings.ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED,
                MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX,
                MLCommonsSettings.ML_COMMONS_CONNECTOR_LEGACY_ACTION_URL_ORIGIN_ENABLED,
                MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_PRIVATE_ENDPOINTS_REGEX,
                MLCommonsSettings.ML_COMMONS_REMOTE_MODEL_ELIGIBLE_NODE_ROLES,
                MLCommonsSettings.ML_COMMONS_LOCAL_MODEL_ELIGIBLE_NODE_ROLES,
                MLCommonsSettings.ML_COMMONS_REMOTE_INFERENCE_ENABLED,
                MLCommonsSettings.ML_COMMONS_LOCAL_MODEL_ENABLED,
                MLCommonsSettings.ML_COMMONS_MEMORY_FEATURE_ENABLED,
                MLCommonsSettings.ML_COMMONS_RAG_PIPELINE_FEATURE_ENABLED,
                MLCommonsSettings.ML_COMMONS_AGENT_FRAMEWORK_ENABLED,
                MLCommonsSettings.ML_COMMONS_MODEL_AUTO_DEPLOY_ENABLE,
                MLCommonsSettings.ML_COMMONS_CONNECTOR_PRIVATE_IP_ENABLED,
                MLCommonsSettings.ML_COMMONS_CONNECTOR_RESTRICTED_IP_PATTERNS,
                MLCommonsSettings.ML_COMMONS_REMOTE_JOB_STATUS_FIELD,
                MLCommonsSettings.ML_COMMONS_REMOTE_JOB_STATUS_COMPLETED_REGEX,
                MLCommonsSettings.ML_COMMONS_REMOTE_JOB_STATUS_CANCELLED_REGEX,
                MLCommonsSettings.ML_COMMONS_REMOTE_JOB_STATUS_CANCELLING_REGEX,
                MLCommonsSettings.ML_COMMONS_REMOTE_JOB_STATUS_EXPIRED_REGEX,
                MLCommonsSettings.ML_COMMONS_REMOTE_JOB_STATUS_FAILED_REGEX,
                MLCommonsSettings.ML_COMMONS_CONTROLLER_ENABLED,
                MLCommonsSettings.ML_COMMONS_OFFLINE_BATCH_INGESTION_ENABLED,
                MLCommonsSettings.ML_COMMONS_OFFLINE_BATCH_INFERENCE_ENABLED,
                MLCommonsSettings.ML_COMMONS_MAX_BATCH_INFERENCE_TASKS,
                MLCommonsSettings.ML_COMMONS_MAX_BATCH_INGESTION_TASKS,
                MLCommonsSettings.ML_COMMONS_BATCH_INGESTION_BULK_SIZE,
                MLCommonsSettings.ML_COMMONS_SAFE_DELETE_WITH_USAGE_CHECK,
                MLCommonsSettings.ML_COMMONS_MULTI_TENANCY_ENABLED,
                MLCommonsSettings.ML_COMMONS_MASTER_KEY_CACHE_TTL_MINUTES,
                MLCommonsSettings.REMOTE_METADATA_TYPE,
                MLCommonsSettings.REMOTE_METADATA_ENDPOINT,
                MLCommonsSettings.REMOTE_METADATA_REGION,
                MLCommonsSettings.REMOTE_METADATA_SERVICE_NAME,
                MLCommonsSettings.ML_COMMONS_MCP_CONNECTOR_ENABLED,
                MLCommonsSettings.ML_COMMONS_MCP_SERVER_ENABLED,
                MLCommonsSettings.ML_COMMONS_METRIC_COLLECTION_ENABLED,
                MLCommonsSettings.ML_COMMONS_STATIC_METRIC_COLLECTION_ENABLED,
                MLCommonsSettings.ML_COMMONS_EXECUTE_TOOL_ENABLED,
                MLCommonsSettings.ML_COMMONS_AGENTIC_MEMORY_ENABLED,
                MLCommonsSettings.ML_COMMONS_REMOTE_AGENTIC_MEMORY_ENABLED,
                MLCommonsSettings.ML_COMMONS_MEMORY_RETENTION_ENABLED,
                MLCommonsSettings.ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED,
                MLCommonsSettings.ML_COMMONS_VERTEXAI_ADC_ENABLED,
                MLCommonsSettings.ML_COMMONS_MUTUAL_TLS_ENABLED,
                MLCommonsSettings.ML_COMMONS_INDEX_INSIGHT_FEATURE_ENABLED,
                MLCommonsSettings.REMOTE_METADATA_GLOBAL_TENANT_ID,
                MLCommonsSettings.REMOTE_METADATA_GLOBAL_RESOURCE_CACHE_TTL,
                MLCommonsSettings.ML_COMMONS_STREAM_ENABLED,
                MLCommonsSettings.ML_COMMONS_MAX_JSON_SIZE,
                MLCommonsSettings.ML_COMMONS_UNIFIED_AGENT_API_ENABLED,
                MLCommonsSettings.ML_COMMONS_AGENTIC_SEARCH_TEMPLATE_ENABLED,
                MLCommonsSettings.ML_COMMONS_MCP_HEADER_PASSTHROUGH_ENABLED,
                MLCommonsSettings.ML_COMMONS_AG_UI_ENABLED,
                MLCommonsSettings.ML_COMMONS_MEMORY_RETENTION_JOB_INTERVAL_HOURS,
                MLCommonsSettings.ML_COMMONS_MEMORY_RETENTION_JOB_THROTTLE_SECONDS,
                MLCommonsSettings.ML_COMMONS_MEMORY_ORPHAN_TTL_DAYS,
                MLCommonsSettings.ML_COMMONS_MEMORY_WORKING_MEMORY_TTL_DAYS,
                MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_SESSION_RETENTION_DAYS,
                MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_SESSION_MAX_COUNT,
                MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_LONG_TERM_MAX_COUNT,
                MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_HISTORY_MAX_COUNT,
                MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_ENABLED,
                MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_EMBEDDING_MODEL_ID,
                MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_SEARCH_TIMEOUT,
                MLCommonsSettings.ML_COMMONS_CONNECTOR_AUTH_ENABLED,
                MLCommonsSettings.ML_COMMONS_TRUSTED_OAUTH2_TOKEN_ENDPOINTS_REGEX,
                MLCommonsSettings.ML_COMMONS_OAUTH2_TOKEN_CACHE_MAX_SECONDS,
                MLCommonsSettings.ML_COMMONS_CONNECTOR_OAUTH2_EXTENSION_GRANTS
            );
        return settings;
    }

    /**
     *
     * Search processors for Retrieval Augmented Generation
     *
     */

    @Override
    public List<SearchPlugin.SearchExtSpec<?>> getSearchExts() {
        List<SearchPlugin.SearchExtSpec<?>> searchExts = new ArrayList<>();

        searchExts
            .add(
                new SearchPlugin.SearchExtSpec<>(
                    GenerativeQAParamExtBuilder.PARAMETER_NAME,
                    input -> new GenerativeQAParamExtBuilder(input),
                    parser -> GenerativeQAParamExtBuilder.parse(parser)
                )
            );

        searchExts
            .add(
                new SearchPlugin.SearchExtSpec<>(
                    MLInferenceRequestParametersExtBuilder.NAME,
                    input -> new MLInferenceRequestParametersExtBuilder(input),
                    parser -> MLInferenceRequestParametersExtBuilder.parse(parser)
                )
            );

        return searchExts;
    }

    @Override
    public Map<String, Processor.Factory<SearchRequestProcessor>> getRequestProcessors(Parameters parameters) {
        Map<String, Processor.Factory<SearchRequestProcessor>> requestProcessors = new HashMap<>();

        requestProcessors
            .put(
                GenerativeQAProcessorConstants.REQUEST_PROCESSOR_TYPE,
                new GenerativeQARequestProcessor.Factory(this.mlFeatureEnabledSetting)
            );
        requestProcessors
            .put(
                MLInferenceSearchRequestProcessor.TYPE,
                new MLInferenceSearchRequestProcessor.Factory(parameters.client, parameters.namedXContentRegistry)
            );
        return requestProcessors;
    }

    @Override
    public Map<String, Processor.Factory<SearchResponseProcessor>> getResponseProcessors(Parameters parameters) {
        Map<String, Processor.Factory<SearchResponseProcessor>> responseProcessors = new HashMap<>();

        responseProcessors
            .put(
                GenerativeQAProcessorConstants.RESPONSE_PROCESSOR_TYPE,
                new GenerativeQAResponseProcessor.Factory(this.client, this.mlFeatureEnabledSetting)
            );

        responseProcessors
            .put(
                MLInferenceSearchResponseProcessor.TYPE,
                new MLInferenceSearchResponseProcessor.Factory(parameters.client, parameters.namedXContentRegistry)
            );

        return responseProcessors;
    }

    @Override
    public void loadExtensions(ExtensionLoader loader) {
        externalToolFactories = new HashMap<>();
        for (MLCommonsExtension extension : loader.loadExtensions(MLCommonsExtension.class)) {
            List<Tool.Factory<? extends Tool>> toolFactories = extension.getToolFactories();
            for (Tool.Factory<? extends Tool> toolFactory : toolFactories) {
                ToolAnnotation toolAnnotation = toolFactory.getClass().getDeclaringClass().getAnnotation(ToolAnnotation.class);
                if (toolAnnotation == null) {
                    throw new IllegalArgumentException(
                        "Missing ToolAnnotation for Tool " + toolFactory.getClass().getDeclaringClass().getSimpleName()
                    );
                }
                String annotationValue = toolAnnotation.value();
                externalToolFactories.put(annotationValue, toolFactory);
            }
        }
    }

    /**
     * To get ingest processors
     */
    @Override
    public Map<String, org.opensearch.ingest.Processor.Factory> getProcessors(org.opensearch.ingest.Processor.Parameters parameters) {
        Map<String, org.opensearch.ingest.Processor.Factory> processors = new HashMap<>();
        NamedXContentRegistry contentRegistry = new NamedXContentRegistry(getNamedXContent());

        processors
            .put(
                MLInferenceIngestProcessor.TYPE,
                new MLInferenceIngestProcessor.Factory(parameters.scriptService, parameters.client, contentRegistry)
            );
        return Collections.unmodifiableMap(processors);
    }

    @Override
    public Collection<SystemIndexDescriptor> getSystemIndexDescriptors(Settings settings) {
        List<SystemIndexDescriptor> systemIndexDescriptors = new ArrayList<>();
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_AGENT_INDEX, "ML Commons Agent Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_CONFIG_INDEX, "ML Commons Configuration Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_CONNECTOR_INDEX, "ML Commons Connector Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_CONTROLLER_INDEX, "ML Commons Controller Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_MODEL_GROUP_INDEX, "ML Commons Model Group Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_MODEL_INDEX, "ML Commons Model Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_TASK_INDEX, "ML Commons Task Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_MEMORY_META_INDEX, "ML Commons Memory Meta Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_MEMORY_MESSAGE_INDEX, "ML Commons Memory Message Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_STOP_WORDS_INDEX, "ML Commons Stop Words Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(MCP_SESSION_MANAGEMENT_INDEX, "ML Commons MCP session management Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(MCP_TOOLS_INDEX, "ML Commons MCP tools Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_JOBS_INDEX, "ML Commons Jobs Index"));
        systemIndexDescriptors.add(new SystemIndexDescriptor(ML_AGENTIC_MEMORY_INDEX_PATTERN, "ML Commons Agentic Memory Index Pattern"));
        systemIndexDescriptors
            .add(new SystemIndexDescriptor(ML_CONTEXT_MANAGEMENT_TEMPLATES_INDEX, "ML Commons Context Management Index "));
        systemIndexDescriptors
            .add(new SystemIndexDescriptor(ML_AGENTIC_SEARCH_TEMPLATES_INDEX, "ML Commons Agentic Search Templates Index"));

        return systemIndexDescriptors;
    }

    @Override
    public Map<String, AnalysisModule.AnalysisProvider<TokenizerFactory>> getTokenizers() {
        return Map.of(HFModelTokenizer.NAME, HFModelTokenizerFactory::new);
    }

    @Override
    public List<PreConfiguredTokenizer> getPreConfiguredTokenizers() {
        List<PreConfiguredTokenizer> tokenizers = new ArrayList<>();
        tokenizers
            .add(PreConfiguredTokenizer.singleton(HFModelTokenizerFactory.DEFAULT_TOKENIZER_NAME, HFModelTokenizerFactory::createDefault));
        tokenizers
            .add(
                PreConfiguredTokenizer
                    .singleton(
                        HFModelTokenizerFactory.DEFAULT_MULTILINGUAL_TOKENIZER_NAME,
                        HFModelTokenizerFactory::createDefaultMultilingual
                    )
            );
        return tokenizers;
    }

    @Override
    public Map<String, AnalysisModule.AnalysisProvider<AnalyzerProvider<? extends Analyzer>>> getAnalyzers() {
        return Map.of(HFModelTokenizer.NAME, HFModelAnalyzerProvider::new);
    }

    @Override
    public List<PreBuiltAnalyzerProviderFactory> getPreBuiltAnalyzerProviderFactories() {
        List<PreBuiltAnalyzerProviderFactory> factories = new ArrayList<>();
        factories
            .add(
                new PreBuiltAnalyzerProviderFactory(
                    HFModelTokenizerFactory.DEFAULT_TOKENIZER_NAME,
                    PreBuiltCacheFactory.CachingStrategy.ONE,
                    () -> new HFModelAnalyzer(HFModelTokenizerFactory::createDefault)
                )
            );
        factories
            .add(
                new PreBuiltAnalyzerProviderFactory(
                    HFModelTokenizerFactory.DEFAULT_MULTILINGUAL_TOKENIZER_NAME,
                    PreBuiltCacheFactory.CachingStrategy.ONE,
                    () -> new HFModelAnalyzer(HFModelTokenizerFactory::createDefaultMultilingual)
                )
            );
        return factories;
    }

    public String getJobType() {
        return ML_COMMONS_JOBS_TYPE;
    }

    @Override
    public String getJobIndex() {
        return CommonValue.ML_JOBS_INDEX;
    }

    @Override
    public ScheduledJobRunner getJobRunner() {
        return MLJobRunner.getInstance();
    }

    @Override
    public ScheduledJobParser getJobParser() {
        return (parser, id, jobDocVersion) -> MLJobParameter.parse(parser);
    }

    @Override
    public Collection<Class<? extends LifecycleComponent>> getGuiceServiceClasses() {
        // Registers the holder so Guice constructs it and injects the JobScheduler LockService. The
        // LockService impl lives in the job-scheduler plugin and is only reachable at runtime via this
        // node-level binding (bound by JobSchedulerPluginModule); ml-commons compiles against the SPI
        // interface only. This is the upstream-sanctioned way (used by security-analytics) for a guest
        // plugin to obtain a LockService for use outside a scheduled job run.
        return Collections.singletonList(GuiceHolder.class);
    }

    /**
     * Guice service holder that captures the node's shared {@link LockService} and hands it to
     * {@link MemoryRetentionJobProcessor}, so the on-demand retention trigger can acquire the SAME cluster-wide
     * lock the scheduled run uses. Injection is the only supported way to reach the LockService implementation
     * (which is provided at runtime by the job-scheduler plugin) from ml-commons code that is not itself a
     * scheduled-job callback.
     *
     * <p>The LockService is wired via OPTIONAL METHOD injection, NOT constructor injection: a constructor
     * parameter makes LockService a hard Guice binding, so on any harness where the job-scheduler plugin is not
     * installed (e.g. integ-test clusters, some unit harnesses) node startup fails with an unsatisfied binding.
     * An optional setter lets Guice skip the injection when no LockService binding exists, leaving the processor
     * on its per-JVM {@link MemoryRetentionJobProcessor#isRunning} guard only. When job-scheduler IS present the
     * setter fires at node start and the on-demand path gets the shared cluster-wide lock.
     */
    public static class GuiceHolder extends AbstractLifecycleComponent {

        public GuiceHolder() {}

        @Inject(optional = true)
        public void setLockService(final LockService lockService) {
            MemoryRetentionJobProcessor.setLockService(lockService);
        }

        @Override
        protected void doStart() {}

        @Override
        protected void doStop() {}

        @Override
        protected void doClose() {}
    }
}

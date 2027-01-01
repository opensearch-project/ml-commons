/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.prediction;

import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_JVM_HEAP_MEM_THRESHOLD;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_SYNC_UP_JOB_INTERVAL_IN_SECONDS;
import static org.opensearch.ml.utils.TestData.IRIS_DATA_SIZE;
import static org.opensearch.ml.utils.TestData.TIME_FIELD;

import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.tests.util.LuceneTestCase;
import org.junit.Rule;
import org.junit.rules.ExpectedException;
import org.opensearch.action.ActionRequestValidationException;
import org.opensearch.common.action.ActionFuture;
import org.opensearch.common.settings.Settings;
import org.opensearch.ml.action.MLCommonsIntegTestCase;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.dataframe.ColumnMeta;
import org.opensearch.ml.common.dataframe.ColumnType;
import org.opensearch.ml.common.dataframe.ColumnValue;
import org.opensearch.ml.common.dataframe.DataFrame;
import org.opensearch.ml.common.dataframe.DefaultDataFrame;
import org.opensearch.ml.common.dataframe.DoubleValue;
import org.opensearch.ml.common.dataframe.Row;
import org.opensearch.ml.common.dataset.DataFrameInputDataset;
import org.opensearch.ml.common.dataset.MLInputDataset;
import org.opensearch.ml.common.dataset.SearchQueryInputDataset;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.input.parameter.rcf.FitRCFParams;
import org.opensearch.ml.common.transport.MLTaskResponse;
import org.opensearch.ml.common.transport.prediction.MLPredictionTaskAction;
import org.opensearch.ml.common.transport.prediction.MLPredictionTaskRequest;
import org.opensearch.ml.utils.TestData;
import org.opensearch.test.OpenSearchIntegTestCase;

import com.google.common.collect.ImmutableList;

@OpenSearchIntegTestCase.SuiteScopeTestCase
@OpenSearchIntegTestCase.ClusterScope(scope = OpenSearchIntegTestCase.Scope.SUITE, numDataNodes = 2)
public class PredictionITTests extends MLCommonsIntegTestCase {
    private static String irisIndexName;
    private static String kMeansModelId;
    private static String batchRcfModelId;
    private static String fitRcfModelId;
    private static String linearRegressionModelId;
    private static String logisticRegressionModelId;
    private static final int batchRcfDataSize = 100;

    /**
     * set ML_COMMONS_SYNC_UP_JOB_INTERVAL_IN_SECONDS to 0 to disable ML_COMMONS_SYNC_UP_JOB
     * the cluster will be pre-created with the settings at startup
     */
    public PredictionITTests() {
        super(
            Settings
                .builder()
                .put(ML_COMMONS_SYNC_UP_JOB_INTERVAL_IN_SECONDS.getKey(), 0)
                // Keep prediction tests independent of transient heap pressure; breaker behavior has dedicated tests.
                .put(ML_COMMONS_JVM_HEAP_MEM_THRESHOLD.getKey(), 100)
                .build()
        );
    }

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    @Override
    public void setupSuiteScopeCluster() throws Exception {
        irisIndexName = "iris_data_for_prediction_it";
        loadIrisData(irisIndexName);

        // TODO: open these lines when this bug fix merged https://github.com/oracle/tribuo/issues/223
        // modelId = trainKmeansWithIrisData(irisIndexName, false);
        // MLModel kMeansModel = getModel(kMeansModelId);
        // assertNotNull(kMeansModel);

        batchRcfModelId = trainBatchRCFWithDataFrame(500, false);
        fitRcfModelId = trainFitRCFWithDataFrame(500, false);
        linearRegressionModelId = trainLinearRegressionWithDataFrame(100, false);
        logisticRegressionModelId = trainLogisticRegressionWithIrisData(irisIndexName, false);
        MLModel batchRcfModel = getModel(batchRcfModelId);
        assertNotNull(batchRcfModel);
    }

    @LuceneTestCase.AwaitsFix(bugUrl = "https://github.com/oracle/tribuo/issues/223")
    public void testPredictionWithSearchInput_KMeans() {
        MLInputDataset inputDataset = new SearchQueryInputDataset(ImmutableList.of(irisIndexName), irisDataQuery());
        predictAndVerify(kMeansModelId, inputDataset, FunctionName.KMEANS, null, IRIS_DATA_SIZE);
    }

    @LuceneTestCase.AwaitsFix(bugUrl = "https://github.com/oracle/tribuo/issues/223")
    public void testPredictionWithDataInput_KMeans() {
        MLInputDataset inputDataset = new DataFrameInputDataset(irisDataFrame());
        predictAndVerify(kMeansModelId, inputDataset, FunctionName.KMEANS, null, IRIS_DATA_SIZE);
    }

    public void testPredictionWithoutDataset_KMeans() {
        exceptionRule.expect(ActionRequestValidationException.class);
        exceptionRule.expectMessage("input data can't be null");
        MLInput mlInput = MLInput.builder().algorithm(FunctionName.KMEANS).build();
        MLPredictionTaskRequest predictionRequest = new MLPredictionTaskRequest(kMeansModelId, mlInput, null, null);
        ActionFuture<MLTaskResponse> predictionFuture = client().execute(MLPredictionTaskAction.INSTANCE, predictionRequest);
        predictionFuture.actionGet();
    }

    @LuceneTestCase.AwaitsFix(bugUrl = "https://github.com/oracle/tribuo/issues/223")
    public void testPredictionWithEmptyDataset_KMeans() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("No document found");
        MLInputDataset emptySearchInputDataset = emptyQueryInputDataSet(irisIndexName);
        MLInput mlInput = MLInput.builder().algorithm(FunctionName.KMEANS).inputDataset(emptySearchInputDataset).build();
        MLPredictionTaskRequest predictionRequest = new MLPredictionTaskRequest(kMeansModelId, mlInput, null, null);
        ActionFuture<MLTaskResponse> predictionFuture = client().execute(MLPredictionTaskAction.INSTANCE, predictionRequest);
        predictionFuture.actionGet();
    }

    public void testPredictionWithSearchInput_LogisticRegression() {
        MLInputDataset inputDataset = new SearchQueryInputDataset(
            ImmutableList.of(irisIndexName),
            irisDataQueryPredictLogisticRegression()
        );
        predictAndVerify(logisticRegressionModelId, inputDataset, FunctionName.LOGISTIC_REGRESSION, null, IRIS_DATA_SIZE);
    }

    public void testPredictionWithDataFrame_BatchRCF() {
        MLInputDataset inputDataset = new DataFrameInputDataset(TestData.constructTestDataFrame(batchRcfDataSize));
        predictAndVerify(batchRcfModelId, inputDataset, FunctionName.BATCH_RCF, null, batchRcfDataSize);
    }

    public void testPredictionWithDataFrame_FitRCF() {
        MLInputDataset inputDataset = new DataFrameInputDataset(TestData.constructTestDataFrame(batchRcfDataSize, true));
        DataFrame dataFrame = predictAndVerify(
            fitRcfModelId,
            inputDataset,
            FunctionName.FIT_RCF,
            FitRCFParams.builder().timeField(TIME_FIELD).build(),
            batchRcfDataSize
        );
    }

    public void testPredictionWithDataFrame_LinearRegression() {
        int size = 1;
        int feet = 20;
        ColumnMeta[] columnMetas = new ColumnMeta[] { new ColumnMeta("feet", ColumnType.DOUBLE) };
        List<Row> rows = new ArrayList<>();
        rows.add(new Row(new ColumnValue[] { new DoubleValue(feet) }));
        DataFrame inputDataFrame = new DefaultDataFrame(columnMetas, rows);
        MLInputDataset inputDataset = new DataFrameInputDataset(inputDataFrame);
        DataFrame dataFrame = predictAndVerify(
            linearRegressionModelId,
            inputDataset,
            FunctionName.LINEAR_REGRESSION,
            getLinearRegressionParams(),
            size
        );
        ColumnValue value = dataFrame.getRow(0).getValue(0);
        assertNotNull(value);
    }
}

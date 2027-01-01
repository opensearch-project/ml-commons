/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.connector.functions.preprocess;

import static org.opensearch.ml.common.utils.StringUtils.convertScriptStringToJsonString;

import java.util.Map;

import org.opensearch.ml.common.dataset.TextSimilarityInputDataSet;
import org.opensearch.ml.common.dataset.remote.RemoteInferenceInputDataSet;
import org.opensearch.ml.common.input.MLInput;

public class CohereRerankPreProcessFunction extends ConnectorPreProcessFunction {

    public CohereRerankPreProcessFunction() {
        this.returnDirectlyForRemoteInferenceInput = true;
    }

    @Override
    public void validate(MLInput mlInput) {
        if (!(mlInput.getInputDataset() instanceof TextSimilarityInputDataSet)) {
            throw new IllegalArgumentException("This pre_process_function can only support TextSimilarityInputDataSet");
        }
        // Cohere rerank rejects a blank query, or documents that are all null or blank, with only "Invalid parameter
        // combination". A rerank search pipeline sends empty documents when document_fields are not in a hit's _source.
        TextSimilarityInputDataSet inputData = (TextSimilarityInputDataSet) mlInput.getInputDataset();
        if (inputData.getQueryText().isBlank()) {
            throw new IllegalArgumentException("The rerank query text is empty or blank.");
        }
        if (inputData.getTextDocs().stream().allMatch(doc -> doc == null || doc.isBlank())) {
            throw new IllegalArgumentException(
                "All documents to rerank are empty or blank. In a rerank search pipeline, check that the document_fields are in each"
                    + " hit's _source or requested with stored_fields."
            );
        }
    }

    @Override
    public RemoteInferenceInputDataSet process(MLInput mlInput) {
        TextSimilarityInputDataSet inputData = (TextSimilarityInputDataSet) mlInput.getInputDataset();
        Map<String, Object> processedResult = Map
            .of(
                "parameters",
                Map.of("query", inputData.getQueryText(), "documents", inputData.getTextDocs(), "top_n", inputData.getTextDocs().size())
            );
        return RemoteInferenceInputDataSet.builder().parameters(convertScriptStringToJsonString(processedResult)).build();
    }
}

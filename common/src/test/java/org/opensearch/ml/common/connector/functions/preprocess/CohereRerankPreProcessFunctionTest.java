/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.connector.functions.preprocess;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.dataset.TextDocsInputDataSet;
import org.opensearch.ml.common.dataset.TextSimilarityInputDataSet;
import org.opensearch.ml.common.dataset.remote.RemoteInferenceInputDataSet;
import org.opensearch.ml.common.input.MLInput;

public class CohereRerankPreProcessFunctionTest {
    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    CohereRerankPreProcessFunction function;

    TextSimilarityInputDataSet textSimilarityInputDataSet;
    TextDocsInputDataSet textDocsInputDataSet;

    @Before
    public void setUp() {
        function = new CohereRerankPreProcessFunction();
        textSimilarityInputDataSet = TextSimilarityInputDataSet.builder().queryText("test").textDocs(Arrays.asList("hello")).build();
        textDocsInputDataSet = TextDocsInputDataSet.builder().docs(Arrays.asList("hello", "world")).build();
    }

    @Test
    public void process_NullInput() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Preprocess function input can't be null");
        function.apply(null);
    }

    @Test
    public void process_WrongInput() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("This pre_process_function can only support TextSimilarityInputDataSet");
        MLInput mlInput = MLInput.builder().algorithm(FunctionName.TEXT_EMBEDDING).inputDataset(textDocsInputDataSet).build();
        function.apply(mlInput);
    }

    @Test
    public void process_BlankQuery() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("The rerank query text is empty or blank.");
        TextSimilarityInputDataSet dataSet = TextSimilarityInputDataSet.builder().queryText(" ").textDocs(Arrays.asList("hello")).build();
        function.apply(MLInput.builder().algorithm(FunctionName.TEXT_SIMILARITY).inputDataset(dataSet).build());
    }

    @Test
    public void process_AllDocumentsEmpty() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule
            .expectMessage(
                "All documents to rerank are empty or blank. In a rerank search pipeline, check that the document_fields are in each"
                    + " hit's _source or requested with stored_fields."
            );
        TextSimilarityInputDataSet dataSet = TextSimilarityInputDataSet
            .builder()
            .queryText("test")
            .textDocs(Arrays.asList("", " "))
            .build();
        function.apply(MLInput.builder().algorithm(FunctionName.TEXT_SIMILARITY).inputDataset(dataSet).build());
    }

    @Test
    public void process_SingleBlankDocument() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("All documents to rerank are empty or blank.");
        TextSimilarityInputDataSet dataSet = TextSimilarityInputDataSet.builder().queryText("test").textDocs(Arrays.asList(" ")).build();
        function.apply(MLInput.builder().algorithm(FunctionName.TEXT_SIMILARITY).inputDataset(dataSet).build());
    }

    @Test
    public void process_NullAndBlankDocuments() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("All documents to rerank are empty or blank.");
        TextSimilarityInputDataSet dataSet = TextSimilarityInputDataSet
            .builder()
            .queryText("test")
            .textDocs(Arrays.asList(null, ""))
            .build();
        function.apply(MLInput.builder().algorithm(FunctionName.TEXT_SIMILARITY).inputDataset(dataSet).build());
    }

    @Test
    public void process_SomeDocumentsEmpty() {
        TextSimilarityInputDataSet dataSet = TextSimilarityInputDataSet
            .builder()
            .queryText("test")
            .textDocs(Arrays.asList("hello", ""))
            .build();
        RemoteInferenceInputDataSet result = function
            .apply(MLInput.builder().algorithm(FunctionName.TEXT_SIMILARITY).inputDataset(dataSet).build());
        assertEquals("[\"hello\",\"\"]", result.getParameters().get("documents"));
        assertEquals("2", result.getParameters().get("top_n"));
    }

    @Test
    public void process_CorrectInput() {
        MLInput mlInput = MLInput.builder().algorithm(FunctionName.TEXT_SIMILARITY).inputDataset(textSimilarityInputDataSet).build();
        RemoteInferenceInputDataSet dataSet = function.apply(mlInput);
        assertEquals(3, dataSet.getParameters().size());
        assertEquals("test", dataSet.getParameters().get("query"));
        assertEquals("[\"hello\"]", dataSet.getParameters().get("documents"));
        assertEquals("1", dataSet.getParameters().get("top_n"));
    }
}

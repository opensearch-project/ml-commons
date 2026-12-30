/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.opensearch.ml.engine.algorithms.question_answering;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.engine.algorithms.question_answering.QAConstants.*;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.ArgumentCaptor;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.model.MLModelConfig;
import org.opensearch.ml.common.output.model.ModelTensor;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.engine.algorithms.question_answering.sentence.DefaultSentenceSegmenter;
import org.opensearch.ml.engine.algorithms.question_answering.sentence.Sentence;
import org.opensearch.ml.engine.algorithms.question_answering.sentence.SentenceSegmenter;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.djl.modality.Input;
import ai.djl.modality.Output;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.translate.TranslatorContext;
import lombok.extern.log4j.Log4j2;

@Log4j2
public class SentenceHighlightingQATranslatorTest {

    private SentenceHighlightingQATranslator translator;
    private TranslatorContext translatorContext;
    private List<Sentence> sentences;

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        // Create test data
        String question = "What are the impacts of climate change?";
        String textContext = "Many coastal cities face increased flooding during storms. "
            + "Farmers are experiencing unpredictable growing seasons and crop failures. "
            + "Scientists predict these environmental shifts will continue to accelerate. "
            + "Global temperatures have risen significantly over the past century. "
            + "Polar ice caps are melting at an alarming rate.";

        // Create real sentences using the actual segmenter
        SentenceSegmenter segmenter = new DefaultSentenceSegmenter();
        sentences = segmenter.segment(textContext);

        // Create mocks
        translator = SentenceHighlightingQATranslator.builder().build();
        translatorContext = mock(TranslatorContext.class);
    }

    @Test
    public void testProcessInput_BasicValidation() {
        // This test verifies that the translator is properly initialized
        assertNotNull(translator);
        assertNotNull(translator.getSegmenter());
        assertEquals(DefaultSentenceSegmenter.class, translator.getSegmenter().getClass());

        // The tokenizer will be initialized in prepare() method
        assertNull(translator.getTokenizer());
    }

    @Test
    public void testProcessOutput_WithRelevantSentences() {
        // Mock context with sentences
        when(translatorContext.getAttachment(KEY_SENTENCES)).thenReturn(sentences);
        
        // Mock model output with sentence indices
        NDArray mockOutput = mock(NDArray.class);
        when(mockOutput.getShape()).thenReturn(new Shape(2));
        when(mockOutput.toLongArray()).thenReturn(new long[]{0, 3}); // Indices of relevant sentences
        
        NDList mockList = new NDList(mockOutput);
        
        // Process output
        Output output = translator.processOutput(translatorContext, mockList);
        
        // Verify results
        assertNotNull(output);
        byte[] bytes = output.getData().getAsBytes();
        ModelTensors tensorOutput = ModelTensors.fromBytes(bytes);
        List<ModelTensor> modelTensorsList = tensorOutput.getMlModelTensors();
        
        // Should have one tensor with the highlights
        assertEquals(1, modelTensorsList.size());
        ModelTensor highlightsTensor = modelTensorsList.get(0);
        assertEquals(FIELD_HIGHLIGHTS, highlightsTensor.getName());
        
        // Get the highlights from the dataAsMap
        @SuppressWarnings("unchecked")
        Map<String, Object> dataMap = (Map<String, Object>) highlightsTensor.getDataAsMap();
        assertNotNull(dataMap);
        
        // Should have no error
        assertNull(dataMap.get(FIELD_ERROR));
        
        // Should have highlights
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> highlights = (List<Map<String, Object>>) dataMap.get(FIELD_HIGHLIGHTS);
        assertNotNull(highlights);
        assertEquals(2, highlights.size());
        
        // Verify first highlight
        Map<String, Object> firstHighlight = highlights.get(0);
        assertEquals(0.0, firstHighlight.get(FIELD_POSITION));
        assertEquals("Many coastal cities face increased flooding during storms.", firstHighlight.get(FIELD_TEXT));
        assertEquals(0.0, firstHighlight.get(FIELD_START));
        assertEquals(58.0, firstHighlight.get(FIELD_END));
        
        // Verify second highlight
        Map<String, Object> secondHighlight = highlights.get(1);
        assertEquals(3.0, secondHighlight.get(FIELD_POSITION));
        assertEquals("Global temperatures have risen significantly over the past century.", secondHighlight.get(FIELD_TEXT));
        assertEquals(208.0, secondHighlight.get(FIELD_START));
        assertEquals(275.0, secondHighlight.get(FIELD_END));
    }

    @Test
    public void testProcessOutput_WithNoRelevantSentences() {
        // Mock context with sentences
        when(translatorContext.getAttachment(KEY_SENTENCES)).thenReturn(sentences);
        
        // Mock model output - empty array to indicate no relevant sentences
        NDArray mockOutput = mock(NDArray.class);
        when(mockOutput.getShape()).thenReturn(new Shape(0));
        when(mockOutput.toLongArray()).thenReturn(new long[]{}); // Empty array = no relevant sentences
        
        NDList mockList = new NDList(mockOutput);
        
        // Process output
        Output output = translator.processOutput(translatorContext, mockList);
        
        // Verify results
        assertNotNull(output);
        byte[] bytes = output.getData().getAsBytes();
        ModelTensors tensorOutput = ModelTensors.fromBytes(bytes);
        List<ModelTensor> modelTensorsList = tensorOutput.getMlModelTensors();
        
        // Should have one tensor with the error
        assertEquals(1, modelTensorsList.size());
        ModelTensor errorTensor = modelTensorsList.get(0);
        assertEquals(FIELD_ERROR, errorTensor.getName());
        
        // Get the error from the dataAsMap
        @SuppressWarnings("unchecked")
        Map<String, Object> dataMap = (Map<String, Object>) errorTensor.getDataAsMap();
        assertNotNull(dataMap);
        
        // Should have an error message
        assertNotNull(dataMap.get(FIELD_ERROR));
        assertEquals("No relevant sentences found", dataMap.get(FIELD_ERROR));
        
        // Should have an empty highlights list
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> highlights = (List<Map<String, Object>>) dataMap.get(FIELD_HIGHLIGHTS);
        assertNotNull(highlights);
        assertEquals(0, highlights.size());
    }

    @Test
    public void testProcessOutput_WithEmptyNDList() {
        // Mock context with sentences
        when(translatorContext.getAttachment(KEY_SENTENCES)).thenReturn(sentences);
        
        // Process output with empty NDList
        Output output = translator.processOutput(translatorContext, new NDList());
        
        // Verify results
        assertNotNull(output);
        byte[] bytes = output.getData().getAsBytes();
        ModelTensors tensorOutput = ModelTensors.fromBytes(bytes);
        List<ModelTensor> modelTensorsList = tensorOutput.getMlModelTensors();
        
        // Should have one tensor with the error
        assertEquals(1, modelTensorsList.size());
        ModelTensor errorTensor = modelTensorsList.get(0);
        
        // Get the error from the dataAsMap
        @SuppressWarnings("unchecked")
        Map<String, Object> dataMap = (Map<String, Object>) errorTensor.getDataAsMap();
        assertNotNull(dataMap);
        
        // Should have an error message
        assertNotNull(dataMap.get(FIELD_ERROR));
        
        // Should have an empty highlights list
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> highlights = (List<Map<String, Object>>) dataMap.get(FIELD_HIGHLIGHTS);
        assertNotNull(highlights);
        assertEquals(0, highlights.size());
    }

    @Test
    public void testProcessOutput_WithNoSentences() {
        // Mock context with no sentences
        when(translatorContext.getAttachment(KEY_SENTENCES)).thenReturn(new ArrayList<>());
        
        // Mock model output
        NDArray mockOutput = mock(NDArray.class);
        when(mockOutput.getShape()).thenReturn(new Shape(0));
        when(mockOutput.toLongArray()).thenReturn(new long[0]);
        
        NDList mockList = new NDList(mockOutput);
        
        // Process output
        Output output = translator.processOutput(translatorContext, mockList);
        
        // Verify results
        assertNotNull(output);
        byte[] bytes = output.getData().getAsBytes();
        ModelTensors tensorOutput = ModelTensors.fromBytes(bytes);
        List<ModelTensor> modelTensorsList = tensorOutput.getMlModelTensors();
        
        // Should have one tensor with the error
        assertEquals(1, modelTensorsList.size());
        ModelTensor errorTensor = modelTensorsList.get(0);
        
        // Get the error from the dataAsMap
        @SuppressWarnings("unchecked")
        Map<String, Object> dataMap = (Map<String, Object>) errorTensor.getDataAsMap();
        assertNotNull(dataMap);
        
        // Should have an error message
        assertNotNull(dataMap.get(FIELD_ERROR));
        assertEquals("No sentences found in context", dataMap.get(FIELD_ERROR));
        
        // Should have an empty highlights list
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> highlights = (List<Map<String, Object>>) dataMap.get(FIELD_HIGHLIGHTS);
        assertNotNull(highlights);
        assertEquals(0, highlights.size());
    }

    @Test
    public void testCreateDefault() {
        MLModelConfig modelConfig = mock(MLModelConfig.class);
        SentenceHighlightingQATranslator translator = SentenceHighlightingQATranslator.create(modelConfig);
        assertNotNull(translator);
        assertNotNull(translator.getSegmenter());
        assertEquals(DefaultSentenceSegmenter.class, translator.getSegmenter().getClass());
    }

    @Test
    public void testCreateSentenceIdsArray_MapsEveryContextTokenToItsSentence() throws Exception {
        String context = "One two. Three four. Five six.";
        int[] ids = sentenceIds(512, "What?", context, 0);
        // [CLS] what ? [SEP] one two . three four . five six . [SEP]
        int[] expected = { -100, -100, -100, -100, 0, 0, 0, 1, 1, 1, 2, 2, 2, -100 };
        assertEquals(java.util.Arrays.toString(expected), java.util.Arrays.toString(ids));
    }

    @Test
    public void testCreateSentenceIdsArray_BlankQuestion() throws Exception {
        // A whitespace-only question passes input validation and has no tokens: [CLS] [SEP] context [SEP]
        int[] ids = sentenceIds(512, " ", "One two. Three four. Five six.", 0);
        int[] expected = { -100, -100, 0, 0, 0, 1, 1, 1, 2, 2, 2, -100 };
        assertEquals(java.util.Arrays.toString(expected), java.util.Arrays.toString(ids));
    }

    @Test
    public void testCreateSentenceIdsArray_TokenizerWithoutSecondSegmentTypeIds() throws Exception {
        // ModernBERT-style pair templates give the context type ID 0, like the question.
        Path fixture = Paths.get(getClass().getResource("../tokenize/tokenizer.json").toURI());
        Path path = tempFolder.newFolder().toPath().resolve("tokenizer.json");
        java.nio.file.Files.writeString(path, java.nio.file.Files.readString(fixture).replaceAll("\"type_id\":\\s*1", "\"type_id\": 0"));
        HuggingFaceTokenizer tokenizer = HuggingFaceTokenizer.builder().optTokenizerPath(path).build();
        String context = "One two. Three four. Five six.";
        Encoding encoding = tokenizer.encode("What?", context);
        assertEquals("[0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]", java.util.Arrays.toString(encoding.getTypeIds()));

        int[] ids = SentenceHighlightingQATranslator
            .builder()
            .build()
            .createSentenceIdsArray(encoding, "What?", context, new DefaultSentenceSegmenter().segment(context));
        int[] expected = { -100, -100, -100, -100, 0, 0, 0, 1, 1, 1, 2, 2, 2, -100 };
        assertEquals(java.util.Arrays.toString(expected), java.util.Arrays.toString(ids));
    }

    @Test
    public void testCreateSentenceIdsArray_IrregularWhitespaceAndPunctuation() throws Exception {
        String context = "Alpha, beta.\n\nGamma (delta) epsilon.   Zeta eta theta.";
        List<Sentence> segmented = new DefaultSentenceSegmenter().segment(context);
        assertEquals(3, segmented.size());
        assertTokensInTheirSentences(512, "Which?", context, segmented, 0);
    }

    @Test
    public void testCreateSentenceIdsArray_OverflowChunksKeepContextOffsets() throws Exception {
        StringBuilder context = new StringBuilder();
        String[] words = { "alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta", "iota", "kappa" };
        for (String word : words) {
            context.append(word).append(" one, ").append(word).append(" two. ");
        }
        String text = context.toString().trim();
        List<Sentence> segmented = new DefaultSentenceSegmenter().segment(text);
        HuggingFaceTokenizer tokenizer = tokenizer(16);
        int chunks = 1 + tokenizer.encode("Which?", text).getOverflowing().length;
        assertTrue(chunks > 2);
        for (int chunk = 0; chunk < chunks; chunk++) {
            assertTokensInTheirSentences(16, "Which?", text, segmented, chunk);
        }
    }

    @Test
    public void testCreateSentenceIdsArray_EmojiBeforeTokens() throws Exception {
        // token offsets count code points, sentence indices count UTF-16 chars; each emoji is two UTF-16 chars
        String context = "A 😀 😀 😀 b. Cc dd. Ee ff.";
        List<Sentence> segmented = new DefaultSentenceSegmenter().segment(context);
        assertEquals(3, segmented.size());
        Encoding encoding = encoding(512, "What?", context, 0);
        int[] ids = SentenceHighlightingQATranslator.builder().build().createSentenceIdsArray(encoding, "What?", context, segmented);
        String[] tokens = encoding.getTokens();
        List<String> mapped = new java.util.ArrayList<>();
        for (int i = 0; i < tokens.length; i++) {
            if (ids[i] != IGNORE_TOKEN_ID) {
                mapped.add(tokens[i] + ":" + ids[i]);
            }
        }
        assertEquals("[a:0, [UNK]:0, [UNK]:0, [UNK]:0, b:0, .:0, cc:1, dd:1, .:1, ee:2, ff:2, .:2]", mapped.toString());
    }

    @Test
    public void testReplaceUnpairedSurrogates_KeepsPairsAndLength() {
        assertEquals("a\uFFFDb", SentenceHighlightingQATranslator.replaceUnpairedSurrogates("a\uD83Db"));
        assertEquals("a\uFFFDb", SentenceHighlightingQATranslator.replaceUnpairedSurrogates("a\uDE00b"));
        assertEquals("\uFFFD\uFFFD", SentenceHighlightingQATranslator.replaceUnpairedSurrogates("\uDE00\uD83D"));
        assertEquals("a\uD83D\uDE00\uFFFD", SentenceHighlightingQATranslator.replaceUnpairedSurrogates("a\uD83D\uDE00\uD83D"));
        String wellFormed = "a \uD83D\uDE00 b";
        assertSame(wellFormed, SentenceHighlightingQATranslator.replaceUnpairedSurrogates(wellFormed));
    }

    @Test
    public void testProcessInput_UnpairedSurrogateInContext() throws Exception {
        // the tokenizer decodes a string with an unpaired surrogate lossily, which moves every later token offset
        String context = "Alpha \uD83D beta. Gamma \uD83D\uDE00 delta.";
        HuggingFaceTokenizer tokenizer = tokenizer(512);
        NDManager manager = mock(NDManager.class);
        when(manager.create(any(int[].class))).thenReturn(mock(NDArray.class));
        when(manager.create(any(long[].class))).thenReturn(mock(NDArray.class));
        when(translatorContext.getNDManager()).thenReturn(manager);
        Input input = new Input();
        input.add(MLInput.QUESTION_FIELD, "What?");
        input.add(MLInput.CONTEXT_FIELD, context);
        input.add(HIGHLIGHTING_MODEL_CHUNK_NUMBER_KEY, "0");

        SentenceHighlightingQATranslator.builder().tokenizer(tokenizer).build().processInput(translatorContext, input);

        ArgumentCaptor<int[]> sentenceIds = ArgumentCaptor.forClass(int[].class);
        verify(manager).create(sentenceIds.capture());
        int[] ids = sentenceIds.getValue();
        String[] tokens = tokenizer.encode("What?", SentenceHighlightingQATranslator.replaceUnpairedSurrogates(context)).getTokens();
        List<String> mapped = new java.util.ArrayList<>();
        for (int i = 0; i < tokens.length; i++) {
            if (ids[i] != IGNORE_TOKEN_ID) {
                mapped.add(tokens[i] + ":" + ids[i]);
            }
        }
        assertEquals("[alpha:0, beta:0, .:0, gamma:1, [UNK]:1, delta:1, .:1]", mapped.toString());
    }

    private HuggingFaceTokenizer tokenizer(int maxLength) throws Exception {
        Path path = Paths.get(getClass().getResource("../tokenize/tokenizer.json").toURI());
        return HuggingFaceTokenizer
            .builder()
            .optTokenizerPath(path)
            .optMaxLength(maxLength)
            .optStride(4)
            .optWithOverflowingTokens(true)
            .optTruncateSecondOnly()
            .optPadding(false)
            .build();
    }

    private Encoding encoding(int maxLength, String question, String context, int chunk) throws Exception {
        Encoding encoding = tokenizer(maxLength).encode(question, context);
        return chunk == 0 ? encoding : encoding.getOverflowing()[chunk - 1];
    }

    private int[] sentenceIds(int maxLength, String question, String context, int chunk) throws Exception {
        List<Sentence> segmented = new DefaultSentenceSegmenter().segment(context);
        return SentenceHighlightingQATranslator
            .builder()
            .build()
            .createSentenceIdsArray(encoding(maxLength, question, context, chunk), question, context, segmented);
    }

    private void assertTokensInTheirSentences(int maxLength, String question, String context, List<Sentence> segmented, int chunk)
        throws Exception {
        Encoding encoding = encoding(maxLength, question, context, chunk);
        int[] ids = SentenceHighlightingQATranslator.builder().build().createSentenceIdsArray(encoding, question, context, segmented);
        String[] tokens = encoding.getTokens();
        long[] typeIds = encoding.getTypeIds();
        long[] special = encoding.getSpecialTokenMask();
        int mapped = 0;
        for (int i = 0; i < tokens.length; i++) {
            if (typeIds[i] != 1 || special[i] == 1) {
                assertEquals("token " + i + " " + tokens[i], IGNORE_TOKEN_ID, ids[i]);
                continue;
            }
            String piece = tokens[i].replace("##", "");
            String sentence = segmented.get(ids[i]).getText().toLowerCase(java.util.Locale.ROOT);
            assertTrue("chunk " + chunk + " token " + tokens[i] + " -> " + sentence, sentence.contains(piece));
            mapped++;
        }
        assertTrue(mapped > 0);
    }
}

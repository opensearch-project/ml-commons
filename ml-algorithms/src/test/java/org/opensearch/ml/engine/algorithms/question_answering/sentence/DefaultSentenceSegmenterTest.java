/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.opensearch.ml.engine.algorithms.question_answering.sentence;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.Test;

public class DefaultSentenceSegmenterTest {

    private final DefaultSentenceSegmenter segmenter = new DefaultSentenceSegmenter();

    private List<String> texts(String text) {
        return segmenter.segment(text).stream().map(Sentence::getText).collect(Collectors.toList());
    }

    @Test
    public void testEnglishUnchanged() {
        assertEquals(
            List.of("Smith arrived.", "He met the U.S.A. team!", "Was it late?"),
            texts("Smith arrived. He met the U.S.A. team! Was it late?")
        );
    }

    @Test
    public void testJapaneseSentencesWithoutWhitespace() {
        String text = "東京は日本の首都です。人口は約1400万人です！本当ですか？";
        List<Sentence> sentences = segmenter.segment(text);
        assertEquals(List.of("東京は日本の首都です。", "人口は約1400万人です！", "本当ですか？"), texts(text));
        for (Sentence sentence : sentences) {
            assertEquals(sentence.getText(), text.substring(sentence.getStartIndex(), sentence.getEndIndex()));
        }
    }

    @Test
    public void testChineseSimplifiedAndTraditional() {
        assertEquals(List.of("北京是中国的首都。", "人口很多。"), texts("北京是中国的首都。人口很多。"));
        assertEquals(List.of("臺北是臺灣的城市。", "你去過嗎？"), texts("臺北是臺灣的城市。你去過嗎？"));
    }

    @Test
    public void testClosingQuotesAndRepeatedMarksStayWithTheSentence() {
        assertEquals(List.of("彼は「ありがとう。」と言った。", "本当？！", "次です。"), texts("彼は「ありがとう。」と言った。本当？！次です。"));
        assertEquals(List.of("他说：“你好。”然后走了。", "好。"), texts("他说：“你好。”然后走了。好。"));
        assertEquals(List.of("他说\"你好。\"然后走了。", "好。"), texts("他说\"你好。\"然后走了。好。"));
        assertEquals(List.of("他说'你好。'然后走了。", "好。"), texts("他说'你好。'然后走了。好。"));
        assertEquals(List.of("《你好。》是书名。", "好。"), texts("《你好。》是书名。好。"));
    }

    @Test
    public void testIdeographicSpaceBetweenSentences() {
        assertEquals(List.of("東京です。", "次の文です。"), texts("東京です。\u3000次の文です。"));
    }

    @Test
    public void testNoEmptySentenceAtEndOfText() {
        assertEquals(List.of("東京です。"), texts("東京です。"));
        assertEquals(List.of("東京です。"), texts("東京です。\u3000"));
    }

    @Test
    public void testMixedScriptsAndWhitespace() {
        assertEquals(
            List.of("OpenSearchは検索エンジンです。", "It is open source.", "日本語も使えます。"),
            texts("OpenSearchは検索エンジンです。 It is open source. 日本語も使えます。")
        );
    }
}

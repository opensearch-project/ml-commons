/*
 * Copyright 2023 Aryn
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.opensearch.ml.rest;

import static org.opensearch.ml.rest.RestMLRemoteInferenceIT.createConnector;
import static org.opensearch.ml.rest.RestMLRemoteInferenceIT.deployRemoteModel;
import static org.opensearch.ml.utils.TestHelper.OPENAI_CHAT_MODEL;
import static org.opensearch.ml.utils.TestHelper.makeRequest;
import static org.opensearch.ml.utils.TestHelper.toHttpEntity;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.apache.commons.io.FileUtils;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.function.ThrowingRunnable;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.utils.TestHelper;
import org.opensearch.searchpipelines.questionanswering.generative.GenerativeQAProcessorConstants;
import org.opensearch.searchpipelines.questionanswering.generative.llm.LlmIOUtil;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.sun.net.httpserver.HttpServer;

public class RestMLRAGSearchProcessorIT extends MLCommonsRestTestCase {

    private static final String OPENAI_KEY = System.getenv("OPENAI_KEY");
    private static final String OPENAI_CONNECTOR_BLUEPRINT = "{\n"
        + "    \"name\": \"OpenAI Chat Connector\",\n"
        + "    \"description\": \"The connector to public OpenAI model service for GPT 3.5\",\n"
        + "    \"version\": 2,\n"
        + "    \"protocol\": \"http\",\n"
        + "    \"parameters\": {\n"
        + "        \"endpoint\": \"api.openai.com\",\n"
        + "        \"model\": \""
        + OPENAI_CHAT_MODEL
        + "\",\n"
        + "        \"temperature\": 0\n"
        + "    },\n"
        + "    \"credential\": {\n"
        + "        \"openAI_key\": \""
        + OPENAI_KEY
        + "\"\n"
        + "    },\n"
        + "    \"actions\": [\n"
        + "        {\n"
        + "            \"action_type\": \"predict\",\n"
        + "            \"method\": \"POST\",\n"
        + "            \"url\": \"https://${parameters.endpoint}/v1/chat/completions\",\n"
        + "            \"headers\": {\n"
        + "                \"Authorization\": \"Bearer ${credential.openAI_key}\"\n"
        + "            },\n"
        + "            \"request_body\": \"{ \\\"model\\\": \\\"${parameters.model}\\\", \\\"messages\\\": ${parameters.messages}, \\\"temperature\\\": ${parameters.temperature}, \\\"reasoning_effort\\\": \\\"none\\\" }\"\n"
        + "        }\n"
        + "    ]\n"
        + "}";

    private static final String OPENAI_4o_CONNECTOR_BLUEPRINT = "{\n"
        + "    \"name\": \"OpenAI Chat Connector\",\n"
        + "    \"description\": \"The connector to public OpenAI model service for GPT 3.5\",\n"
        + "    \"version\": 2,\n"
        + "    \"protocol\": \"http\",\n"
        + "    \"parameters\": {\n"
        + "        \"endpoint\": \"api.openai.com\",\n"
        + "        \"model\": \""
        + OPENAI_CHAT_MODEL
        + "\",\n"
        + "        \"temperature\": 0\n"
        + "    },\n"
        + "    \"credential\": {\n"
        + "        \"openAI_key\": \""
        + OPENAI_KEY
        + "\"\n"
        + "    },\n"
        + "    \"actions\": [\n"
        + "        {\n"
        + "            \"action_type\": \"predict\",\n"
        + "            \"method\": \"POST\",\n"
        + "            \"url\": \"https://${parameters.endpoint}/v1/chat/completions\",\n"
        + "            \"headers\": {\n"
        + "                \"Authorization\": \"Bearer ${credential.openAI_key}\"\n"
        + "            },\n"
        + "            \"request_body\": \"{ \\\"model\\\": \\\"${parameters.model}\\\", \\\"messages\\\": ${parameters.messages}, \\\"temperature\\\": ${parameters.temperature} , \\\"max_completion_tokens\\\": 300, \\\"reasoning_effort\\\": \\\"none\\\" }\"\n"
        + "        }\n"
        + "    ]\n"
        + "}";

    private static final String AWS_ACCESS_KEY_ID = System.getenv("AWS_ACCESS_KEY_ID");
    private static final String AWS_SECRET_ACCESS_KEY = System.getenv("AWS_SECRET_ACCESS_KEY");
    private static final String AWS_SESSION_TOKEN = System.getenv("AWS_SESSION_TOKEN");
    private static final String GITHUB_CI_AWS_REGION = "us-west-2";

    private static final String BEDROCK_ANTHROPIC_CLAUDE_SONNET_4_5 = "us.anthropic.claude-sonnet-4-5-20250929-v1:0";
    private static final String BEDROCK_ANTHROPIC_CLAUDE_HAIKU_4_5 = "us.anthropic.claude-haiku-4-5-20251001-v1:0";

    private static final String BEDROCK_CONNECTOR_BLUEPRINT_INVOKE = "{\n"
        + "  \"name\": \"Bedrock Connector: claude sonnet 4.5\",\n"
        + "  \"description\": \"The connector to bedrock claude sonnet 4.5 model\",\n"
        + "  \"version\": 1,\n"
        + "  \"protocol\": \"aws_sigv4\",\n"
        + "  \"parameters\": {\n"
        + "    \"region\": \""
        + GITHUB_CI_AWS_REGION
        + "\",\n"
        + "    \"service_name\": \"bedrock\",\n"
        + "    \"model\": \""
        + "us.anthropic.claude-sonnet-4-5-20250929-v1:0"
        + "\",\n"
        + "    \"system_prompt\": \"You are a helpful assistant.\",\n"
        + "\"response_filter\": \"$.content[0].text\""
        + "  },\n"
        + "  \"credential\": {\n"
        + "    \"access_key\": \""
        + AWS_ACCESS_KEY_ID
        + "\",\n"
        + "    \"secret_key\": \""
        + AWS_SECRET_ACCESS_KEY
        + "\",\n"
        + "    \"session_token\": \""
        + AWS_SESSION_TOKEN
        + "\"\n"
        + "  },\n"
        + "  \"actions\": [\n"
        + "        {\n"
        + "            \"action_type\": \""
        + "predict"
        + "\",\n"
        + "            \"method\": \"POST\",\n"
        + "            \"headers\": {\n"
        + "                \"content-type\": \"application/json\"\n"
        + "            },\n"
        + "            \"url\": \"https://bedrock-runtime."
        + GITHUB_CI_AWS_REGION
        + ".amazonaws.com/model/"
        + "us.anthropic.claude-sonnet-4-5-20250929-v1:0"
        + "/invoke\",\n"
        + "           \"request_body\": \"{\\\"messages\\\":[{\\\"role\\\": \\\"user\\\", \\\"content\\\":[ {\\\"type\\\": \\\"text\\\", \\\"text\\\":\\\"${parameters.inputs}\\\"}]}], \\\"max_tokens\\\":300, \\\"temperature\\\":0.5,  \\\"anthropic_version\\\":\\\"bedrock-2023-05-31\\\" }\"\n"
        + "        }\n"
        + "    ]\n"
        + "}";

    static final String BEDROCK_CONVERSE_CONNECTOR_BLUEPRINT2 = "{\n"
        + "  \"name\": \"Bedrock Connector: claude sonnet 4.5\",\n"
        + "  \"description\": \"The connector to bedrock claude sonnet 4.5 model\",\n"
        + "  \"version\": 1,\n"
        + "  \"protocol\": \"aws_sigv4\",\n"
        + "  \"client_config\": {\n"
        + "    \"max_connection\": 200\n"
        + "  },\n"
        + "  \"parameters\": {\n"
        + "    \"region\": \""
        + GITHUB_CI_AWS_REGION
        + "\",\n"
        + "    \"service_name\": \"bedrock\",\n"
        + "    \"model\": \""
        + BEDROCK_ANTHROPIC_CLAUDE_SONNET_4_5
        + "\",\n"
        + "    \"system_prompt\": \"You are a helpful assistant.\"\n"
        + "  },\n"
        + "  \"credential\": {\n"
        + "    \"access_key\": \""
        + AWS_ACCESS_KEY_ID
        + "\",\n"
        + "    \"secret_key\": \""
        + AWS_SECRET_ACCESS_KEY
        + "\",\n"
        + "    \"session_token\": \""
        + AWS_SESSION_TOKEN
        + "\"\n"
        + "  },\n"
        + "  \"actions\": [\n"
        + "        {\n"
        + "            \"action_type\": \"predict\",\n"
        + "            \"method\": \"POST\",\n"
        + "            \"headers\": {\n"
        + "                \"content-type\": \"application/json\"\n"
        + "            },\n"
        + "            \"url\": \"https://bedrock-runtime."
        + GITHUB_CI_AWS_REGION
        + ".amazonaws.com/model/"
        + BEDROCK_ANTHROPIC_CLAUDE_SONNET_4_5
        + "/converse\",\n"
        + "            \"request_body\": \"{ \\\"system\\\": [{\\\"text\\\": \\\"you are a helpful assistant.\\\"}], \\\"messages\\\": ${parameters.messages} , \\\"inferenceConfig\\\": {\\\"temperature\\\": 0.0, \\\"maxTokens\\\": 1000} }\"\n"
        + "        }\n"
        + "    ]\n"
        + "}";

    private static final String BEDROCK_DOCUMENT_CONVERSE_CONNECTOR_BLUEPRINT2 = "{\n"
        + "  \"name\": \"Bedrock Connector: claude haiku 4.5\",\n"
        + "  \"description\": \"The connector to bedrock claude haiku 4.5 model\",\n"
        + "  \"version\": 1,\n"
        + "  \"protocol\": \"aws_sigv4\",\n"
        + "  \"client_config\": {\n"
        + "    \"max_connection\": 200\n"
        + "  },\n"
        + "  \"parameters\": {\n"
        + "    \"region\": \""
        + GITHUB_CI_AWS_REGION
        + "\",\n"
        + "    \"service_name\": \"bedrock\",\n"
        + "    \"model\": \""
        + BEDROCK_ANTHROPIC_CLAUDE_HAIKU_4_5
        + "\",\n"
        + "    \"system_prompt\": \"You are a helpful assistant.\"\n"
        + "  },\n"
        + "  \"credential\": {\n"
        + "    \"access_key\": \""
        + AWS_ACCESS_KEY_ID
        + "\",\n"
        + "    \"secret_key\": \""
        + AWS_SECRET_ACCESS_KEY
        + "\",\n"
        + "    \"session_token\": \""
        + AWS_SESSION_TOKEN
        + "\"\n"
        + "  },\n"
        + "  \"actions\": [\n"
        + "        {\n"
        + "            \"action_type\": \"predict\",\n"
        + "            \"method\": \"POST\",\n"
        + "            \"headers\": {\n"
        + "                \"content-type\": \"application/json\"\n"
        + "            },\n"
        + "            \"url\": \"https://bedrock-runtime."
        + GITHUB_CI_AWS_REGION
        + ".amazonaws.com/model/"
        + BEDROCK_ANTHROPIC_CLAUDE_HAIKU_4_5
        + "/converse\",\n"
        + "            \"request_body\": \"{ \\\"messages\\\": ${parameters.messages} , \\\"inferenceConfig\\\": {\\\"temperature\\\": 0.0, \\\"maxTokens\\\": 1000} }\"\n"
        + "        }\n"
        + "    ]\n"
        + "}";

    private static final String BEDROCK_CONNECTOR_BLUEPRINT = BEDROCK_CONNECTOR_BLUEPRINT_INVOKE;

    private static final String BEDROCK_CONVERSE_CONNECTOR_BLUEPRINT = BEDROCK_CONVERSE_CONNECTOR_BLUEPRINT2;

    private static final String COHERE_KEY = System.getenv("COHERE_KEY");
    private static final String COHERE_CONNECTOR_BLUEPRINT = "{\n"
        + "    \"name\": \"Cohere Chat Model\",\n"
        + "    \"description\": \"The connector to Cohere's public chat API\",\n"
        + "    \"version\": \"1\",\n"
        + "    \"protocol\": \"http\",\n"
        + "    \"client_config\": {\n"
        + "        \"max_connection\": 30,\n"
        + "        \"connection_timeout\": 120,\n"
        + "        \"read_timeout\": 120\n"
        + "    },\n"
        + "    \"credential\": {\n"
        + "        \"cohere_key\": \""
        + COHERE_KEY
        + "\"\n"
        + "    },\n"
        + "    \"parameters\": {\n"
        + "        \"model\": \"command-r-08-2024\"\n"
        + "    },\n"
        + "    \"actions\": [\n"
        + "        {\n"
        + "            \"action_type\": \"predict\",\n"
        + "            \"method\": \"POST\",\n"
        + "            \"url\": \"https://api.cohere.ai/v1/chat\",\n"
        + "            \"headers\": {\n"
        + "                \"Authorization\": \"Bearer ${credential.cohere_key}\",\n"
        + "                \"Request-Source\": \"unspecified:opensearch\"\n"
        + "            },\n"
        + "            \"request_body\": \"{ \\\"message\\\": \\\"${parameters.inputs}\\\", \\\"model\\\": \\\"${parameters.model}\\\" }\" \n"
        + "        }\n"
        + "    ]\n"
        + "}";

    private static final String MOCK_LLM_CONNECTOR_BLUEPRINT = "{\n"
        + "    \"name\": \"Mock LLM Connector\",\n"
        + "    \"version\": 1,\n"
        + "    \"protocol\": \"http\",\n"
        + "    \"credential\": {\n"
        + "        \"key\": \"unused\"\n"
        + "    },\n"
        + "    \"actions\": [\n"
        + "        {\n"
        + "            \"action_type\": \"predict\",\n"
        + "            \"method\": \"POST\",\n"
        + "            \"url\": \"http://127.0.0.1:%d/v1/chat/completions\",\n"
        + "            \"request_body\": \"{ \\\"model\\\": \\\"${parameters.model}\\\", \\\"messages\\\": ${parameters.messages} }\"\n"
        + "        }\n"
        + "    ]\n"
        + "}";

    private static final String PIPELINE_TEMPLATE = "{\n"
        + "  \"response_processors\": [\n"
        + "    {\n"
        + "      \"retrieval_augmented_generation\": {\n"
        + "        \"tag\": \"%s\",\n"
        + "        \"description\": \"%s\",\n"
        + "        \"model_id\": \"%s\",\n"
        + "        \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_field_list\": [\"%s\"]\n"
        + "      }\n"
        + "    }\n"
        + "  ]\n"
        + "}";

    // In some cases, we do not want a system prompt to be sent to an LLM.
    private static final String PIPELINE_TEMPLATE2 = "{\n"
        + "  \"response_processors\": [\n"
        + "    {\n"
        + "      \"retrieval_augmented_generation\": {\n"
        + "        \"tag\": \"%s\",\n"
        + "        \"description\": \"%s\",\n"
        + "        \"model_id\": \"%s\",\n"
        // + " \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_field_list\": [\"%s\"]\n"
        + "      }\n"
        + "    }\n"
        + "  ]\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"llm_question\": \"%s\",\n"
        + "        \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_WITH_IMAGE_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d,\n"
        + "        \"llm_messages\": [{ \"role\": \"user\", \"content\": [{\"type\": \"text\", \"text\": \"%s\"}, {\"image\": {\"format\": \"%s\", \"%s\": \"%s\"}}] }]\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_WITH_DOCUMENT_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d,\n"
        + "        \"llm_messages\": [{ \"role\": \"user\", \"content\": [{\"type\": \"text\", \"text\": \"%s\"}, {\"document\": {\"format\": \"%s\", \"name\": \"%s\", \"data\": \"%s\"}}] }]\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_WITH_IMAGE_AND_DOCUMENT_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"llm_question\": \"%s\",\n"
        + "        \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d,\n"
        + "        \"llm_messages\": [{ \"role\": \"user\", \"content\": [{\"type\": \"text\", \"text\": \"%s\"}, {\"image\": {\"format\": \"%s\", \"%s\": \"%s\"}} , {\"document\": {\"format\": \"%s\", \"name\": \"%s\", \"data\": \"%s\"}}] }]\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_WITH_CONVO_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"llm_question\": \"%s\",\n"
        + "        \"memory_id\": \"%s\",\n"
        + "        \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_WITH_CONVO_WITH_LLM_RESPONSE_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"llm_question\": \"%s\",\n"
        + "        \"memory_id\": \"%s\",\n"
        + "        \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d,\n"
        + "        \"llm_response_field\": \"%s\"\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_WITH_CONVO_AND_IMAGE_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"llm_question\": \"%s\",\n"
        + "        \"memory_id\": \"%s\",\n"
        + "        \"system_prompt\": \"%s\",\n"
        + "        \"user_instructions\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d,\n"
        + "        \"llm_messages\": [{ \"role\": \"user\", \"content\": [{\"type\": \"text\", \"text\": \"%s\"}, {\"image\": {\"format\": \"%s\", \"%s\": \"%s\"}}] }]\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BM25_SEARCH_REQUEST_WITH_LLM_RESPONSE_FIELD_TEMPLATE = "{\n"
        + "  \"_source\": [\"%s\"],\n"
        + "  \"query\" : {\n"
        + "    \"match\": {\"%s\": \"%s\"}\n"
        + "  },\n"
        + "   \"ext\": {\n"
        + "      \"generative_qa_parameters\": {\n"
        + "        \"llm_model\": \"%s\",\n"
        + "        \"llm_question\": \"%s\",\n"
        + "        \"context_size\": %d,\n"
        + "        \"message_size\": %d,\n"
        + "        \"timeout\": %d,\n"
        + "        \"llm_response_field\": \"%s\"\n"
        + "      }\n"
        + "  }\n"
        + "}";

    private static final String BEDROCK_ANTHROPIC_CLAUDE = "bedrock/anthropic-claude";
    private static final String BEDROCK_CONVERSE_ANTHROPIC_CLAUDE_SONNET_4_5 = "bedrock-converse/" + BEDROCK_ANTHROPIC_CLAUDE_SONNET_4_5;
    private static final String BEDROCK_CONVERSE_ANTHROPIC_CLAUDE_HAIKU_4_5 = "bedrock-converse/" + BEDROCK_ANTHROPIC_CLAUDE_HAIKU_4_5;
    private static final String TEST_DOC_PATH = "org/opensearch/ml/rest/test_data/";
    private static Set<String> testDocs = Set.of("qa_doc1.json", "qa_doc2.json", "qa_doc3.json");
    private static final String DEFAULT_USER_AGENT = "Kibana";
    protected ClassLoader classLoader = RestMLRAGSearchProcessorIT.class.getClassLoader();
    private static final String INDEX_NAME = "test";

    private static final String ML_RAG_REMOTE_MODEL_GROUP = "rag_remote_model_group";

    private static boolean initialSleepDone = false;

    private HttpServer mockLlm;
    private final List<List<Map<String, Object>>> llmRequests = new CopyOnWriteArrayList<>();
    private final List<Object> llmModels = new CopyOnWriteArrayList<>();

    // "client" gets initialized by the test framework at the instance level
    // so we perform this per test case, not via @BeforeClass.
    @Before
    public void init() throws Exception {

        RestMLRemoteInferenceIT.disableClusterConnectorAccessControl();
        if (!initialSleepDone) {
            waitForClusterSettingPropagation("plugins.ml_commons.connector_access_control_enabled", "false", 10);
            initialSleepDone = true;
        }

        Response response = TestHelper
            .makeRequest(
                client(),
                "PUT",
                "_cluster/settings",
                null,
                "{\"persistent\":{\n"
                    + "        \"plugins.ml_commons.trusted_connector_endpoints_regex\": [\n"
                    + "            \"^https://runtime\\\\.sagemaker\\\\..*\\\\.amazonaws\\\\.com/.*$\",\n"
                    + "            \"^https://api\\\\.openai\\\\.com/.*$\",\n"
                    + "            \"^https://api\\\\.cohere\\\\.ai/.*$\",\n"
                    + "            \"^https://bedrock.*\\\\.amazonaws.com/.*$\"\n"
                    + "        ]\n"
                    + "    }}",
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, DEFAULT_USER_AGENT))
            );
        assertEquals(200, response.getStatusLine().getStatusCode());

        for (String doc : testDocs) {
            String requestBody = Files.readString(Path.of(classLoader.getResource(TEST_DOC_PATH + doc).toURI()));
            index(INDEX_NAME, requestBody);
        }
    }

    void index(String indexName, String requestBody) throws Exception {
        makeRequest(
            client(),
            "POST",
            indexName + "/_doc",
            null,
            toHttpEntity(requestBody),
            ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, DEFAULT_USER_AGENT))
        );

        Response statsResponse = makeRequest(client(), "GET", indexName, ImmutableMap.of(), "", null);
        assertEquals(RestStatus.OK, TestHelper.restStatus(statsResponse));
        String result = EntityUtils.toString(statsResponse.getEntity());
        assertTrue(result.contains(indexName));
    }

    public void testRagPipelineFeatureDisabled_CreateAndSearchFail() throws Exception {
        String setting = "plugins.ml_commons.rag_pipeline_feature_enabled";

        // The feature check runs before any model call, so no real model is needed.
        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.modelId = "dummy";
        pipelineParameters.context_field = "text";
        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = "dummy";
        requestParameters.llmQuestion = "who is lincoln";

        createSearchPipeline("rag_gate_response", pipelineParameters);
        try {
            createQuestionRewritePipeline("rag_gate_request");
            performSearch(INDEX_NAME, "rag_gate_request", 5, requestParameters);

            updateClusterSettings(setting, false);
            assertRagFeatureDisabled(() -> createSearchPipeline("rag_gate_response_new", pipelineParameters));
            assertRagFeatureDisabled(() -> createQuestionRewritePipeline("rag_gate_request_new"));
            assertRagFeatureDisabled(() -> performSearch(INDEX_NAME, "rag_gate_response", 5, requestParameters));
            assertRagFeatureDisabled(() -> performSearch(INDEX_NAME, "rag_gate_request", 5, requestParameters));

            updateClusterSettings(setting, true);
            performSearch(INDEX_NAME, "rag_gate_request", 5, requestParameters);
        } finally {
            updateClusterSettings(setting, null);
            makeRequest(client(), "DELETE", "/_search/pipeline/rag_gate_*", null, "", null);
        }
    }

    private void assertRagFeatureDisabled(ThrowingRunnable request) {
        ResponseException e = expectThrows(ResponseException.class, request);
        assertTrue(e.getMessage(), e.getMessage().contains(GenerativeQAProcessorConstants.FEATURE_NOT_ENABLED_ERROR_MSG));
    }

    private Response createQuestionRewritePipeline(String pipeline) throws Exception {
        return makeRequest(
            client(),
            "PUT",
            "/_search/pipeline/" + pipeline,
            null,
            "{\"request_processors\": [{\"question_rewrite\": {\"model_id\": \"dummy\"}}]}",
            null
        );
    }

    public void testBM25WithOpenAI() throws Exception {
        // Skip test if key is null or service is unreachable
        if (OPENAI_KEY == null || !isServiceReachable("api.openai.com")) {
            return;
        }
        Response response = createConnector(OPENAI_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "openAI-GPT-3.5 completions", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithOpenAI";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = OPENAI_CHAT_MODEL;
        requestParameters.llmQuestion = "who is lincoln";
        requestParameters.systemPrompt = "You are great at answering questions";
        requestParameters.userInstructions = "Follow my instructions as best you can";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testBM25WithOpenAIWithImage() throws Exception {
        // Skip test if key is null or service is unreachable
        if (OPENAI_KEY == null || !isServiceReachable("api.openai.com")) {
            return;
        }
        Response response = createConnector(OPENAI_4o_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT
            .registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "openAI-" + OPENAI_CHAT_MODEL + " completions", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithOpenAIWithImage";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        byte[] rawImage = FileUtils
            .readFileToByteArray(Path.of(classLoader.getResource(TEST_DOC_PATH + "openai_boardwalk.jpg").toURI()).toFile());
        String imageContent = Base64.getEncoder().encodeToString(rawImage);

        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = OPENAI_CHAT_MODEL;
        requestParameters.llmQuestion = "what is this image";
        requestParameters.systemPrompt = "You are great at answering questions";
        requestParameters.userInstructions = "Follow my instructions as best you can";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.imageFormat = "jpeg";
        requestParameters.imageType = "data";
        requestParameters.imageData = imageContent;
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);

        requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = OPENAI_CHAT_MODEL;
        requestParameters.llmQuestion = "what is this image";
        requestParameters.systemPrompt = "You are great at answering questions";
        requestParameters.userInstructions = "Follow my instructions as best you can";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.imageFormat = "jpeg";
        requestParameters.imageType = "url";
        requestParameters.imageData = "https://images.unsplash.com/photo-1506905925346-21bda4d32df4?w=800";
        Response response3 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap3 = parseResponseToMap(response3);
        ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testBM25WithBedrock() throws Exception {
        // Skip test if key is null
        if (AWS_ACCESS_KEY_ID == null) {
            return;
        }
        Response response = createConnector(BEDROCK_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "Bedrock Anthropic Claude", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithBedrock";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = BEDROCK_ANTHROPIC_CLAUDE;
        requestParameters.llmQuestion = "who is lincoln";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.llmResponseField = "response";
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testBM25WithBedrockConverse() throws Exception {
        // Skip test if key is null
        if (AWS_ACCESS_KEY_ID == null) {
            System.out.println("Skipping testBM25WithBedrockConverse because AWS_ACCESS_KEY_ID is null");
            return;
        }

        System.out.println("Running testBM25WithBedrockConverse");

        Response response = createConnector(BEDROCK_CONVERSE_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "Bedrock Anthropic Claude", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithBedrockConverse";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = BEDROCK_CONVERSE_ANTHROPIC_CLAUDE_SONNET_4_5;
        requestParameters.llmQuestion = "who is lincoln";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testBM25WithBedrockConverseUsingLlmMessages() throws Exception {
        // Skip test if key is null
        if (AWS_ACCESS_KEY_ID == null) {
            System.out.println("Skipping testBM25WithBedrockConverseUsingLlmMessages because AWS_ACCESS_KEY_ID is null");
            return;
        }
        System.out.println("Running testBM25WithBedrockConverseUsingLlmMessages");

        Response response = createConnector(BEDROCK_CONVERSE_CONNECTOR_BLUEPRINT2);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "Bedrock Anthropic Claude", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithBedrockConverseUsingLlmMessages";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        byte[] rawImage = FileUtils
            .readFileToByteArray(Path.of(classLoader.getResource(TEST_DOC_PATH + "openai_boardwalk.jpg").toURI()).toFile());
        String imageContent = Base64.getEncoder().encodeToString(rawImage);

        SearchRequestParameters requestParameters = new SearchRequestParameters();

        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = BEDROCK_CONVERSE_ANTHROPIC_CLAUDE_SONNET_4_5;
        requestParameters.llmQuestion = "describe the image and answer the question: would lincoln have liked this place";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.imageFormat = "jpeg";
        requestParameters.imageType = "data"; // Bedrock does not support URLs
        requestParameters.imageData = imageContent;
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testBM25WithBedrockConverseUsingLlmMessagesForDocumentChat() throws Exception {
        // Skip test if key is null
        if (AWS_ACCESS_KEY_ID == null) {
            System.out.println("Skipping testBM25WithBedrockConverseUsingLlmMessagesForDocumentChat because AWS_ACCESS_KEY_ID is null");
            return;
        }

        System.out.println("Running testBM25WithBedrockConverseUsingLlmMessagesForDocumentChat");
        Response response = createConnector(BEDROCK_DOCUMENT_CONVERSE_CONNECTOR_BLUEPRINT2);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "Bedrock Anthropic Claude", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithBedrockConverseUsingLlmMessagesForDocumentChat";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        // pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline2("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        byte[] docBytes = FileUtils.readFileToByteArray(Path.of(classLoader.getResource(TEST_DOC_PATH + "lincoln.pdf").toURI()).toFile());
        String docContent = Base64.getEncoder().encodeToString(docBytes);

        SearchRequestParameters requestParameters;
        requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = BEDROCK_CONVERSE_ANTHROPIC_CLAUDE_HAIKU_4_5;
        requestParameters.llmQuestion = "use the information from the attached document to tell me something interesting about lincoln";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.documentFormat = "pdf";
        requestParameters.documentName = "lincoln";
        requestParameters.documentData = docContent;
        Response response3 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response3.getStatusLine().getStatusCode());

        Map responseMap3 = parseResponseToMap(response3);
        Map ext = (Map) responseMap3.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testBM25WithOpenAIWithConversation() throws Exception {
        // Skip test if key is null
        if (OPENAI_KEY == null || !isServiceReachable("api.openai.com")) {
            System.out.println("Skipping testBM25WithOpenAIWithConversation because OPENAI_KEY is null or api.openai.com is unreachable");
            return;
        }
        System.out.println("Running testBM25WithOpenAIWithConversation");

        Response response = createConnector(OPENAI_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "openAI-GPT-3.5 completions", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithOpenAIWithConversation";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        String conversationId = createConversation("test_convo_1");
        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = OPENAI_CHAT_MODEL;
        requestParameters.llmQuestion = "who is lincoln";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.conversationId = conversationId;
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);

        String interactionId = (String) rag.get("message_id");
        assertNotNull(interactionId);
    }

    public void testBM25WithOpenAIWithConversationAndImage() throws Exception {
        // Skip test if key is null
        if (OPENAI_KEY == null || !isServiceReachable("api.openai.com")) {
            System.out
                .println("Skipping testBM25WithOpenAIWithConversationAndImage because OPENAI_KEY is null or api.openai.com is unreachable");
            return;
        }
        System.out.println("Running testBM25WithOpenAIWithConversationAndImage");

        Response response = createConnector(OPENAI_4o_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "openAI-GPT-4 completions", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithOpenAIWithConversationAndImage";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        String conversationId = createConversation("test_convo_1");
        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = OPENAI_CHAT_MODEL;
        requestParameters.llmQuestion = "describe the image and answer the question: can you picture lincoln enjoying himself there";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.conversationId = conversationId;
        requestParameters.imageFormat = "jpeg";
        requestParameters.imageType = "url";
        requestParameters.imageData = "https://images.unsplash.com/photo-1506905925346-21bda4d32df4?w=800";
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);

        String interactionId = (String) rag.get("message_id");
        assertNotNull(interactionId);
    }

    public void testBM25WithBedrockWithConversation() throws Exception {
        // Skip test if key is null
        if (AWS_ACCESS_KEY_ID == null) {
            return;
        }
        Response response = createConnector(BEDROCK_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "Bedrock", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithBedrockWithConversation";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        String conversationId = createConversation("test_convo_1");
        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = BEDROCK_ANTHROPIC_CLAUDE;
        requestParameters.llmQuestion = "who is lincoln";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.conversationId = conversationId;
        requestParameters.llmResponseField = "response";
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);

        String interactionId = (String) rag.get("message_id");
        assertNotNull(interactionId);
    }

    public void testBM25WithCohere() throws Exception {
        // Skip test if key is null or service is unreachable
        if (COHERE_KEY == null || !isServiceReachable("api.cohere.ai")) {
            return;
        }
        Response response = createConnector(COHERE_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "Cohere Chat Completion v1", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithCohere";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = LlmIOUtil.COHERE_PROVIDER_PREFIX + "command";
        requestParameters.llmQuestion = "who is lincoln";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testBM25WithCohereUsingLlmResponseField() throws Exception {
        // Skip test if key is null or service is unreachable
        if (COHERE_KEY == null || !isServiceReachable("api.cohere.ai")) {
            return;
        }
        Response response = createConnector(COHERE_CONNECTOR_BLUEPRINT);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(ML_RAG_REMOTE_MODEL_GROUP, "Cohere Chat Completion v1", connectorId);
        responseMap = parseResponseToMap(response);
        String taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);
        response = RestMLRemoteInferenceIT.getTask(taskId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        response = deployRemoteModel(modelId);
        responseMap = parseResponseToMap(response);
        taskId = (String) responseMap.get("task_id");
        waitForTask(taskId, MLTaskState.COMPLETED);

        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testBM25WithCohereUsingLlmResponseField";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = modelId;
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        Response response1 = createSearchPipeline("pipeline_test", pipelineParameters);
        assertEquals(200, response1.getStatusLine().getStatusCode());

        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "president";
        requestParameters.llmModel = "command";
        requestParameters.llmQuestion = "who is lincoln";
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.llmResponseField = "text";
        Response response2 = performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters);
        assertEquals(200, response2.getStatusLine().getStatusCode());

        Map responseMap2 = parseResponseToMap(response2);
        Map ext = (Map) responseMap2.get("ext");
        assertNotNull(ext);
        Map rag = (Map) ext.get("retrieval_augmented_generation");
        assertNotNull(rag);

        // TODO handle errors such as throttling
        String answer = (String) rag.get("answer");
        assertNotNull(answer);
    }

    public void testFollowUpTurnUsesHistory() throws Exception {
        setUpMockLlm();
        String conversationId = createConversation("test_follow_up");

        searchWithConversation("who is lincoln", conversationId);
        searchWithConversation("where was he born", conversationId);

        assertEquals(2, llmRequests.size());
        assertEquals(List.of("system", "user"), roles(llmRequests.get(0)));
        List<Map<String, Object>> messages = llmRequests.get(1);
        assertEquals(List.of("system", "user", "assistant", "user"), roles(messages));
        assertTrue(messages.get(1).toString().contains("who is lincoln"));
        assertTrue(messages.get(2).toString().contains("answer 1"));
        assertTrue(messages.get(3).toString().contains("where was he born"));
    }

    public void testRagStoresMessageInMemory() throws Exception {
        setUpMockLlm();
        String conversationId = createConversation("test_stored_message");

        Map ext = (Map) searchWithConversation("who is lincoln", conversationId).get("ext");
        Map rag = (Map) ext.get("retrieval_augmented_generation");

        Response response = makeRequest(client(), "GET", "/_plugins/_ml/memory/" + conversationId + "/messages", null, "", null);
        List<Map> messages = (List<Map>) parseResponseToMap(response).get("messages");
        assertEquals(1, messages.size());
        Map message = messages.get(0);
        assertEquals(rag.get("message_id"), message.get("message_id"));
        assertEquals("who is lincoln", message.get("input"));
        assertEquals("answer 1", message.get("response"));
        assertEquals("retrieval_augmented_generation", message.get("origin"));
        String metadata = (String) ((Map) message.get("additional_info")).get("metadata");
        assertEquals(testDocs.size(), gson.fromJson(metadata, List.class).size());
    }

    public void testInvalidMemoryIdFails() throws Exception {
        setUpMockLlm();
        searchWithConversation("who is lincoln", createConversation("test_valid_memory"));

        ResponseException e = expectThrows(ResponseException.class, () -> searchWithConversation("who is lincoln", "no_such_memory"));

        assertEquals(404, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("Memory [no_such_memory] not found"));
        // Only the valid search reached the LLM.
        assertEquals(1, llmRequests.size());
    }

    public void testProcessorLevelLlmModel() throws Exception {
        String modelId = setUpMockLlm();
        createRagPipeline(Map.of("model_id", modelId, "llm_model", "processor-llm", "context_field_list", List.of("text")));

        searchWithQaParameters(INDEX_NAME, Map.of("llm_question", "who is lincoln"));
        searchWithQaParameters(INDEX_NAME, Map.of("llm_question", "who is lincoln", "llm_model", "request-llm"));

        // The processor value is the default, and the request value overrides it.
        assertEquals(List.of("processor-llm", "request-llm"), llmModels);
    }

    public void testMultipleContextFields() throws Exception {
        String modelId = setUpMockLlm();
        createRagPipeline(Map.of("model_id", modelId, "context_field_list", List.of("title", "text")));
        String index = "rag_context_fields";
        index(index, "{\"title\": \"title-value\", \"text\": \"text-value\", \"notes\": \"notes-value\"}");
        makeRequest(client(), "POST", index + "/_refresh", null, "", null);

        Map response = searchWithQaParameters(index, Map.of("llm_question", "who is lincoln", "llm_model", "mock-llm"));

        // The unlisted field is in the search hit, so only context_field_list can keep it from the LLM.
        assertTrue(response.get("hits").toString().contains("notes-value"));
        assertEquals(1, llmRequests.size());
        String messages = llmRequests.get(0).toString();
        assertTrue(messages, messages.contains("title-value"));
        assertTrue(messages, messages.contains("text-value"));
        assertFalse(messages, messages.contains("notes-value"));
    }

    public void testCreatePipelineMissingContextFieldListFails() throws Exception {
        // The config is checked before any model call, so no real model is needed.
        assertRagConfigRejected(Map.of("model_id", "dummy"), "[context_field_list] required property is missing");
        assertRagConfigRejected(
            Map.of("model_id", "dummy", "context_field_list", List.of()),
            "[context_field_list] required property can't be empty."
        );
    }

    private void assertRagConfigRejected(Map<String, Object> config, String expectedError) {
        ResponseException e = expectThrows(ResponseException.class, () -> createRagPipeline(config));
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(expectedError));
    }

    private Response createRagPipeline(Map<String, Object> config) throws Exception {
        Map<String, Object> pipeline = Map.of("response_processors", List.of(Map.of("retrieval_augmented_generation", config)));
        return makeRequest(client(), "PUT", "/_search/pipeline/pipeline_test", null, gson.toJson(pipeline), null);
    }

    private Map searchWithQaParameters(String index, Map<String, Object> qaParameters) throws Exception {
        String request = gson.toJson(Map.of("ext", Map.of("generative_qa_parameters", qaParameters)));
        return parseResponseToMap(
            makeRequest(client(), "POST", "/" + index + "/_search", Map.of("search_pipeline", "pipeline_test"), request, null)
        );
    }

    // Starts a mock LLM that records each request and answers "answer 1", "answer 2", ..., and a RAG pipeline that uses it.
    // Returns the ID of the model that calls the mock LLM.
    private String setUpMockLlm() throws Exception {
        Assume
            .assumeFalse(
                "Containerized node cannot reach the test-JVM loopback mock LLM",
                "docker-cluster".equals(System.getProperty("tests.clustername"))
            );
        mockLlm = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        mockLlm.createContext("/", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, Object> requestMap = gson.fromJson(request, Map.class);
            llmModels.add(requestMap.get("model"));
            llmRequests.add((List<Map<String, Object>>) requestMap.get("messages"));
            String answer = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"answer " + llmRequests.size() + "\"}}]}";
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        mockLlm.start();
        updateClusterSettings("plugins.ml_commons.trusted_connector_endpoints_regex", List.of("^http://127\\.0\\.0\\.1:.*$"));
        updateClusterSettings("plugins.ml_commons.connector.private_ip_enabled", true);

        String connector = String.format(Locale.ROOT, MOCK_LLM_CONNECTOR_BLUEPRINT, mockLlm.getAddress().getPort());
        PipelineParameters pipelineParameters = new PipelineParameters();
        pipelineParameters.tag = "testRagWithMemory";
        pipelineParameters.description = "desc";
        pipelineParameters.modelId = registerRemoteModel(connector, "mock LLM", true);
        pipelineParameters.systemPrompt = "You are a helpful assistant";
        pipelineParameters.userInstructions = "none";
        pipelineParameters.context_field = "text";
        createSearchPipeline("pipeline_test", pipelineParameters);
        makeRequest(client(), "POST", INDEX_NAME + "/_refresh", null, "", null);
        return pipelineParameters.modelId;
    }

    @After
    public void stopMockLlm() throws IOException {
        if (mockLlm != null) {
            mockLlm.stop(0);
            updateClusterSettings("plugins.ml_commons.trusted_connector_endpoints_regex", null);
            updateClusterSettings("plugins.ml_commons.connector.private_ip_enabled", null);
        }
    }

    private Map searchWithConversation(String question, String conversationId) throws Exception {
        SearchRequestParameters requestParameters = new SearchRequestParameters();
        requestParameters.source = "text";
        requestParameters.match = "lincoln";
        requestParameters.llmModel = "mock-llm";
        requestParameters.llmQuestion = question;
        requestParameters.contextSize = 5;
        requestParameters.interactionSize = 5;
        requestParameters.timeout = 60;
        requestParameters.conversationId = conversationId;
        return parseResponseToMap(performSearch(INDEX_NAME, "pipeline_test", 5, requestParameters));
    }

    private static List<Object> roles(List<Map<String, Object>> messages) {
        return messages.stream().map(message -> message.get("role")).toList();
    }

    private Response createSearchPipeline(String pipeline, PipelineParameters parameters) throws Exception {
        return makeRequest(
            client(),
            "PUT",
            String.format(Locale.ROOT, "/_search/pipeline/%s", pipeline),
            null,
            toHttpEntity(
                String
                    .format(
                        Locale.ROOT,
                        PIPELINE_TEMPLATE,
                        parameters.tag,
                        parameters.description,
                        parameters.modelId,
                        parameters.systemPrompt,
                        parameters.userInstructions,
                        parameters.context_field
                    )
            ),
            ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, DEFAULT_USER_AGENT))
        );
    }

    // No system prompt
    private Response createSearchPipeline2(String pipeline, PipelineParameters parameters) throws Exception {
        return makeRequest(
            client(),
            "PUT",
            String.format(Locale.ROOT, "/_search/pipeline/%s", pipeline),
            null,
            toHttpEntity(
                String
                    .format(
                        Locale.ROOT,
                        PIPELINE_TEMPLATE2,
                        parameters.tag,
                        parameters.description,
                        parameters.modelId,
                        parameters.userInstructions,
                        parameters.context_field
                    )
            ),
            ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, DEFAULT_USER_AGENT))
        );
    }

    private Response performSearch(String indexName, String pipeline, int size, SearchRequestParameters requestParameters)
        throws Exception {

        // TODO build these templates dynamically
        String httpEntity = requestParameters.llmResponseField != null && requestParameters.conversationId == null
            ? String
                .format(
                    Locale.ROOT,
                    BM25_SEARCH_REQUEST_WITH_LLM_RESPONSE_FIELD_TEMPLATE,
                    requestParameters.source,
                    requestParameters.source,
                    requestParameters.match,
                    requestParameters.llmModel,
                    requestParameters.llmQuestion,
                    requestParameters.contextSize,
                    requestParameters.interactionSize,
                    requestParameters.timeout,
                    requestParameters.llmResponseField
                )
            : (requestParameters.documentData != null && requestParameters.imageType != null)
                ? String
                    .format(
                        Locale.ROOT,
                        BM25_SEARCH_REQUEST_WITH_IMAGE_AND_DOCUMENT_TEMPLATE,
                        requestParameters.source,
                        requestParameters.source,
                        requestParameters.match,
                        requestParameters.llmModel,
                        requestParameters.systemPrompt,
                        requestParameters.userInstructions,
                        requestParameters.contextSize,
                        requestParameters.interactionSize,
                        requestParameters.timeout,
                        requestParameters.llmQuestion,
                        requestParameters.imageFormat,
                        requestParameters.imageType,
                        requestParameters.imageData,
                        requestParameters.documentFormat,
                        requestParameters.documentName,
                        requestParameters.documentData
                    )
            : (requestParameters.documentData != null)
                ? String
                    .format(
                        Locale.ROOT,
                        BM25_SEARCH_REQUEST_WITH_DOCUMENT_TEMPLATE,
                        requestParameters.source,
                        requestParameters.source,
                        requestParameters.match,
                        requestParameters.llmModel,
                        requestParameters.userInstructions,
                        requestParameters.contextSize,
                        requestParameters.interactionSize,
                        requestParameters.timeout,
                        requestParameters.llmQuestion,
                        requestParameters.documentFormat,
                        requestParameters.documentName,
                        requestParameters.documentData
                    )
            : (requestParameters.conversationId != null && requestParameters.imageType != null)
                ? String
                    .format(
                        Locale.ROOT,
                        BM25_SEARCH_REQUEST_WITH_CONVO_AND_IMAGE_TEMPLATE,
                        requestParameters.source,
                        requestParameters.source,
                        requestParameters.match,
                        requestParameters.llmModel,
                        requestParameters.llmQuestion,
                        requestParameters.conversationId,
                        requestParameters.systemPrompt,
                        requestParameters.userInstructions,
                        requestParameters.contextSize,
                        requestParameters.interactionSize,
                        requestParameters.timeout,
                        requestParameters.llmQuestion,
                        requestParameters.imageFormat,
                        requestParameters.imageType,
                        requestParameters.imageData
                    )
            : (requestParameters.imageType != null)
                ? String
                    .format(
                        Locale.ROOT,
                        BM25_SEARCH_REQUEST_WITH_IMAGE_TEMPLATE,
                        requestParameters.source,
                        requestParameters.source,
                        requestParameters.match,
                        requestParameters.llmModel,
                        requestParameters.systemPrompt,
                        requestParameters.userInstructions,
                        requestParameters.contextSize,
                        requestParameters.interactionSize,
                        requestParameters.timeout,
                        requestParameters.llmQuestion,
                        requestParameters.imageFormat,
                        requestParameters.imageType,
                        requestParameters.imageData
                    )
            : (requestParameters.conversationId == null)
                ? String
                    .format(
                        Locale.ROOT,
                        BM25_SEARCH_REQUEST_TEMPLATE,
                        requestParameters.source,
                        requestParameters.source,
                        requestParameters.match,
                        requestParameters.llmModel,
                        requestParameters.llmQuestion,
                        requestParameters.systemPrompt,
                        requestParameters.userInstructions,
                        requestParameters.contextSize,
                        requestParameters.interactionSize,
                        requestParameters.timeout
                    )
            : (requestParameters.llmResponseField == null)
                ? String
                    .format(
                        Locale.ROOT,
                        BM25_SEARCH_REQUEST_WITH_CONVO_TEMPLATE,
                        requestParameters.source,
                        requestParameters.source,
                        requestParameters.match,
                        requestParameters.llmModel,
                        requestParameters.llmQuestion,
                        requestParameters.conversationId,
                        requestParameters.systemPrompt,
                        requestParameters.userInstructions,
                        requestParameters.contextSize,
                        requestParameters.interactionSize,
                        requestParameters.timeout
                    )
            : String
                .format(
                    Locale.ROOT,
                    BM25_SEARCH_REQUEST_WITH_CONVO_WITH_LLM_RESPONSE_TEMPLATE,
                    requestParameters.source,
                    requestParameters.source,
                    requestParameters.match,
                    requestParameters.llmModel,
                    requestParameters.llmQuestion,
                    requestParameters.conversationId,
                    requestParameters.systemPrompt,
                    requestParameters.userInstructions,
                    requestParameters.contextSize,
                    requestParameters.interactionSize,
                    requestParameters.timeout,
                    requestParameters.llmResponseField
                );
        return makeRequest(
            client(),
            "POST",
            String.format(Locale.ROOT, "/%s/_search", indexName),
            Map.of("search_pipeline", pipeline, "size", String.valueOf(size)),
            toHttpEntity(httpEntity),
            ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, DEFAULT_USER_AGENT))
        );
    }

    private String createConversation(String name) throws Exception {
        Response response = makeRequest(
            client(),
            "POST",
            "/_plugins/_ml/memory",
            null,
            toHttpEntity(String.format(Locale.ROOT, "{\"name\": \"%s\"}", name)),
            ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, DEFAULT_USER_AGENT))
        );
        return (String) ((Map) parseResponseToMap(response)).get("memory_id");
    }

    static class PipelineParameters {
        String tag;
        String description;
        String modelId;
        String systemPrompt;
        String userInstructions;
        String context_field;
    }

    static class SearchRequestParameters {
        String source;
        String match;
        String llmModel;
        String llmQuestion;
        String systemPrompt;
        String userInstructions;
        int contextSize;
        int interactionSize;
        int timeout;
        String conversationId;

        String llmResponseField;
        String imageFormat;
        String imageType;
        String imageData;
        String documentFormat;
        String documentName;
        String documentData;
    }
}

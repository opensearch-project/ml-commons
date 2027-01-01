/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.utils;

import static org.apache.commons.text.StringEscapeUtils.escapeJson;
import static org.opensearch.action.ValidateActions.addValidationError;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AccessController;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.BooleanUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.opensearch.OpenSearchParseException;
import org.opensearch.action.ActionRequestValidationException;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.output.model.ModelTensor;
import org.opensearch.ml.common.output.model.ModelTensorOutput;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.google.gson.TypeAdapter;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import lombok.extern.log4j.Log4j2;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.introspect.DefaultAccessorNamingStrategy;
import tools.jackson.databind.json.JsonMapper;

@Log4j2
public class StringUtils {

    public static final String DEFAULT_ESCAPE_FUNCTION = "\n    String escape(def input) { \n"
        + "      if (input.contains(\"\\\\\")) {\n        input = input.replace(\"\\\\\", \"\\\\\\\\\");\n      }\n"
        + "      if (input.contains(\"\\\"\")) {\n        input = input.replace(\"\\\"\", \"\\\\\\\"\");\n      }\n"
        + "      if (input.contains('\r')) {\n        input = input = input.replace('\r', '\\\\r');\n      }\n"
        + "      if (input.contains(\"\\\\t\")) {\n        input = input.replace(\"\\\\t\", \"\\\\\\\\\\\\t\");\n      }\n"
        + "      if (input.contains('\n')) {\n        input = input.replace('\n', '\\\\n');\n      }\n"
        + "      if (input.contains('\b')) {\n        input = input.replace('\b', '\\\\b');\n      }\n"
        + "      if (input.contains('\f')) {\n        input = input.replace('\f', '\\\\f');\n      }\n"
        + "      return input;"
        + "\n    }\n";

    // Regex allows letters, digits, spaces, hyphens, underscores, and dots.
    private static final Pattern SAFE_INPUT_PATTERN = Pattern.compile("^[\\p{L}\\p{N}\\s.,!?():@\\-_/'\"]*$");

    public static final String SAFE_INPUT_DESCRIPTION = "can only contain letters, numbers, spaces, and basic punctuation (.,!?():@-_'/\")";

    private static volatile MLFeatureEnabledSetting mlFeatureEnabledSetting;

    /**
     * Sets the MLFeatureEnabledSetting instance for accessing dynamic settings.
     * @param setting the MLFeatureEnabledSetting instance
     */
    public static void setMLFeatureEnabledSetting(MLFeatureEnabledSetting setting) {
        mlFeatureEnabledSetting = setting;
    }

    public static final Gson PLAIN_NUMBER_GSON = new GsonBuilder()
        .serializeNulls()
        .registerTypeAdapter(Float.class, new PlainFloatAdapter())
        .registerTypeAdapter(float.class, new PlainFloatAdapter())
        .registerTypeAdapter(Double.class, new PlainDoubleAdapter())
        .registerTypeAdapter(double.class, new PlainDoubleAdapter())
        .create();

    public static final Gson gson;
    static {
        gson = new GsonBuilder()
            .disableHtmlEscaping()
            .registerTypeAdapter(ModelTensor.class, new ToStringTypeAdapter<>(ModelTensor.class))
            .registerTypeAdapter(ModelTensorOutput.class, new ToStringTypeAdapter<>(ModelTensorOutput.class))
            .registerTypeAdapter(ModelTensors.class, new ToStringTypeAdapter<>(ModelTensors.class))
            .serializeNulls()
            .create();
    }
    public static final String TO_STRING_FUNCTION_NAME = ".toString()";

    public static final ObjectMapper MAPPER = JsonMapper
        .builder()
        .accessorNaming(new DefaultAccessorNamingStrategy.Provider().withFirstCharAcceptance(true, true))
        .configure(StreamReadFeature.STRICT_DUPLICATE_DETECTION, true)
        .configure(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, true)
        .build();

    public static boolean isValidJsonString(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }

        try {
            new JSONObject(json);
        } catch (JSONException ex) {
            try {
                new JSONArray(json);
            } catch (JSONException ex1) {
                return false;
            }
        }
        return true;
    }

    public static boolean isJson(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }

        try {
            if (!isValidJsonString(json)) {
                return false;
            }
            // This is to cover such edge case "[]\""
            gson.fromJson(json, Object.class);
            return true;
        } catch (JsonSyntaxException ex) {
            return false;
        }
    }

    /**
     * Checks if the given string is valid JSON or NDJSON (newline-delimited JSON).
     * NDJSON is commonly used for bulk operations in OpenSearch where each line is a separate JSON object.
     *
     * @param json the string to validate
     * @return true if the string is valid JSON or NDJSON, false otherwise
     */
    public static boolean isJsonOrNdjson(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }

        // First check if it's regular JSON
        if (isJson(json)) {
            return true;
        }

        // Check if it's NDJSON (newline-delimited JSON)
        String[] lines = json.split("\\r?\\n");

        // Each non-empty line must be valid JSON
        for (String line : lines) {
            String trimmedLine = line.trim();
            if (!trimmedLine.isEmpty() && !isJson(trimmedLine)) {
                return false;
            }
        }

        return true;
    }

    /**
     * Ensures that a string is properly JSON escaped.
     *
     * <p>This method examines the input string and determines whether it already represents
     * valid JSON content. If the input is valid JSON, it is returned unchanged. Otherwise,
     * the input is treated as a plain string and escaped according to JSON string literal
     * rules.</p>
     *
     * <p>Examples:</p>
     * <pre>
     *   prepareJsonValue("hello")        → "\"hello\""
     *   prepareJsonValue("\"hello\"")        → "\\\"hello\\\""
     *   prepareJsonValue("{\"key\":123}") → {\"key\":123} (valid JSON object, unchanged)
     * </pre>
     * @param input
     * @return
     */
    public static String prepareJsonValue(String input) {
        if (isJson(input)) {
            return input;
        }
        return escapeJson(input);
    }

    public static String toUTF8(String rawString) {
        ByteBuffer buffer = StandardCharsets.UTF_8.encode(rawString);

        String utf8EncodedString = StandardCharsets.UTF_8.decode(buffer).toString();
        return utf8EncodedString;
    }

    public static Map<String, Object> fromJson(String jsonStr, String defaultKey) {
        if (jsonStr == null) {
            throw new IllegalArgumentException("JSON string cannot be null");
        }
        // Check size limit if configured (maxJsonSize = -1 means unlimited)
        if (mlFeatureEnabledSetting != null) {
            int maxJsonSize = mlFeatureEnabledSetting.getMaxJsonSize();
            if (maxJsonSize > 0 && jsonStr.getBytes(StandardCharsets.UTF_8).length > maxJsonSize) {
                throw new IllegalArgumentException(String.format("JSON string size exceeds maximum allowed size (%d bytes)", maxJsonSize));
            }
        }
        try {
            JsonNode jsonNode = MAPPER.readTree(jsonStr);
            if (jsonNode.isObject()) {
                return MAPPER.convertValue(jsonNode, Map.class);
            } else if (jsonNode.isArray()) {
                List<Object> list = MAPPER.convertValue(jsonNode, List.class);
                Map<String, Object> result = new HashMap<>();
                result.put(defaultKey, list);
                return result;
            } else {
                throw new IllegalArgumentException("Unsupported response type");
            }
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Invalid JSON format: " + e.getMessage(), e);
        }
    }

    /**
     * Parses a JSON string and wraps the parsed content under a specified key.
     *
     * <p>This method takes a JSON string containing either a JSON object or JSON array,
     * parses it, and returns a new Map with the parsed content wrapped under the provided
     * wrapping key. This is useful for standardizing response formats or adding a consistent
     * wrapper structure around varying JSON content types.</p>
     *
     * <p>Supported JSON input types:</p>
     * <ul>
     *   <li><strong>JSON Object</strong>: Parsed as a Map and wrapped under the key</li>
     *   <li><strong>JSON Array</strong>: Parsed as a List and wrapped under the key</li>
     * </ul>
     *
     * <p>Examples:</p>
     * <pre>
     *   // JSON Object input
     *   fromJsonWithWrappingKey("{\"name\": \"John\", \"age\": 30}", "user")
     *   // Returns: {"user": {"name": "John", "age": 30}}
     *
     *   // JSON Array input
     *   fromJsonWithWrappingKey("[\"apple\", \"banana\", \"cherry\"]", "fruits")
     *   // Returns: {"fruits": ["apple", "banana", "cherry"]}
     *
     *   // Empty object
     *   fromJsonWithWrappingKey("{}", "data")
     *   // Returns: {"data": {}}
     *
     *   // Empty array
     *   fromJsonWithWrappingKey("[]", "items")
     *   // Returns: {"items": []}
     * </pre>
     *
     * @param jsonStr the JSON string to parse. Must be a valid JSON object or array.
     *                Cannot be null or contain primitive JSON values (string, number, boolean, null).
     * @param wrappingKey the key under which to wrap the parsed JSON content.
     *                    This becomes the single key in the returned Map.
     * @return a new Map containing the parsed JSON content wrapped under the specified key.
     *         The Map will always contain exactly one entry with the wrapping key.
     * @throws IllegalArgumentException if the JSON string contains unsupported types
     *                                  (primitive values like strings, numbers, booleans, or null)
     * @throws com.google.gson.JsonSyntaxException if the input string is not valid JSON
     *
     * @see #fromJson(String, String) for parsing with a default key for arrays only
     */
    public static Map<String, Object> fromJsonWithWrappingKey(String jsonStr, String wrappingKey) {
        Map<String, Object> result = new HashMap<>();
        JsonElement jsonElement = JsonParser.parseString(jsonStr);
        if (jsonElement.isJsonObject()) {
            Map parsedMap = gson.fromJson(jsonElement, Map.class);
            result.put(wrappingKey, parsedMap);
        } else if (jsonElement.isJsonArray()) {
            List<Object> list = gson.fromJson(jsonElement, List.class);
            result.put(wrappingKey, list);
        } else {
            throw new IllegalArgumentException("Unsupported response type");
        }
        return result;
    }

    public static Map<String, String> filteredParameterMap(Map<String, ?> parameterObjs, Set<String> allowedList) {
        Map<String, String> parameters = new HashMap<>();
        Set<String> filteredKeys = new HashSet<>(parameterObjs.keySet());
        filteredKeys.retainAll(allowedList);
        for (String key : filteredKeys) {
            Object value = parameterObjs.get(key);
            if (value == null) {
                // A JSON null means the field is not set; don't store it as the string "null".
                continue;
            }
            try {
                AccessController.doPrivileged((PrivilegedExceptionAction<Void>) () -> {
                    if (value instanceof String) {
                        parameters.put(key, (String) value);
                    } else {
                        parameters.put(key, gson.toJson(value));
                    }
                    return null;
                });
            } catch (PrivilegedActionException e) {
                throw new RuntimeException(e);
            }
        }
        return parameters;
    }

    @SuppressWarnings("removal")
    public static Map<String, String> getParameterMap(Map<String, ?> parameterObjs) {
        Map<String, String> parameters = new HashMap<>();
        if (parameterObjs == null)
            return parameters;
        for (String key : parameterObjs.keySet()) {
            Object value = parameterObjs.get(key);
            try {
                AccessController.doPrivileged((PrivilegedExceptionAction<Void>) () -> {
                    if (value instanceof String) {
                        parameters.put(key, (String) value);
                    } else {
                        parameters.put(key, gson.toJson(value));
                    }
                    return null;
                });
            } catch (PrivilegedActionException e) {
                throw new RuntimeException(e);
            }
        }
        return parameters;
    }

    @SuppressWarnings("removal")
    public static String toJson(Object value) {
        try {
            return AccessController.doPrivileged((PrivilegedExceptionAction<String>) () -> {
                if (value instanceof String) {
                    return (String) value;
                } else {
                    try {
                        return MAPPER.writeValueAsString(value);
                    } catch (JacksonException e) {
                        throw new RuntimeException("Failed to serialize to JSON", e);
                    }
                }
            });
        } catch (PrivilegedActionException e) {
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("removal")
    public static Map<String, String> convertScriptStringToJsonString(Map<String, Object> processedInput) {
        Map<String, String> parameterStringMap = new HashMap<>();
        try {
            AccessController.doPrivileged((PrivilegedExceptionAction<Void>) () -> {
                Map<String, Object> parametersMap = (Map<String, Object>) processedInput.getOrDefault("parameters", Map.of());
                for (String key : parametersMap.keySet()) {
                    if (parametersMap.get(key) instanceof String) {
                        parameterStringMap.put(key, (String) parametersMap.get(key));
                    } else {
                        parameterStringMap.put(key, gson.toJson(parametersMap.get(key)));
                    }
                }
                return null;
            });
        } catch (PrivilegedActionException e) {
            log.error("Error processing parameters", e);
            throw new RuntimeException(e);
        }
        return parameterStringMap;
    }

    public static List<String> processTextDocs(List<String> inputDocs) {
        List<String> docs = new ArrayList<>();
        for (String doc : inputDocs) {
            docs.add(processTextDoc(doc));
        }
        return docs;
    }

    public static String processTextDoc(String doc) {
        if (doc != null) {
            String gsonString = gson.toJson(doc);
            // in 2.9, user will add " before and after string
            // gson.toString(string) will add extra " before after string, so need to remove
            return gsonString.substring(1, gsonString.length() - 1);
        } else {
            return null;
        }
    }

    public static String addDefaultMethod(String functionScript) {
        if (!containsEscapeMethod(functionScript) && isEscapeUsed(functionScript)) {
            return DEFAULT_ESCAPE_FUNCTION + functionScript;
        }
        return functionScript;
    }

    public static boolean patternExist(String input, String patternString) {
        Pattern pattern = Pattern.compile(patternString);
        Matcher matcher = pattern.matcher(input);
        return matcher.find();
    }

    public static boolean isEscapeUsed(String input) {
        return patternExist(input, "(?<!\\bString\\s+)\\bescape\\s*\\(");
    }

    public static boolean containsEscapeMethod(String input) {
        return patternExist(input, "String\\s+escape\\s*\\(\\s*(def|String)\\s+.*?\\)\\s*\\{?");
    }

    /**
     * This method will define if we should print out model id with the error message or not.
     * @param errorMessage
     * @param modelId
     * @param isHidden
     * @return
     */
    public static String getErrorMessage(String errorMessage, String modelId, Boolean isHidden) {
        if (BooleanUtils.isTrue(isHidden)) {
            return errorMessage;
        } else {
            return errorMessage + " Model ID: " + modelId;
        }
    }

    /**
     * Collects the prefixes of the toString() method calls present in the values of the given map.
     *
     * @param map A map containing key-value pairs where the values may contain toString() method calls.
     * @return A list of prefixes for the toString() method calls found in the map values.
     */
    public static List<String> collectToStringPrefixes(Map<String, String> map) {
        List<String> prefixes = new ArrayList<>();
        for (String key : map.keySet()) {
            String value = map.get(key);
            if (value != null) {
                Pattern pattern = Pattern.compile("\\$\\{parameters\\.(.+?)\\.toString\\(\\)\\}");
                Matcher matcher = pattern.matcher(value);
                while (matcher.find()) {
                    String prefix = matcher.group(1);
                    prefixes.add(prefix);
                }
            }
        }
        return prefixes;
    }

    /**
     * Parses the given parameters map and processes the values containing toString() method calls.
     *
     * @param parameters A map containing key-value pairs where the values may contain toString() method calls.
     * @return A new map with the processed values for the toString() method calls.
     */
    public static Map<String, String> parseParameters(Map<String, String> parameters) {
        if (parameters != null) {
            List<String> toStringParametersPrefixes = collectToStringPrefixes(parameters);

            if (!toStringParametersPrefixes.isEmpty()) {
                for (String prefix : toStringParametersPrefixes) {
                    String value = parameters.get(prefix);
                    if (value != null) {
                        parameters.put(prefix + TO_STRING_FUNCTION_NAME, processTextDoc(value));
                    }
                }
            }
        }
        return parameters;
    }

    public static String obtainFieldNameFromJsonPath(String jsonPath) {
        String[] parts = jsonPath.split("\\.");

        // Get the last part which is the field name
        return parts[parts.length - 1];
    }

    public static String getJsonPath(String jsonPathWithSource) {
        // Find the index of the first occurrence of "$."
        int startIndex = jsonPathWithSource.indexOf("$.");

        // Extract the substring from the startIndex to the end of the input string
        return (startIndex != -1) ? jsonPathWithSource.substring(startIndex) : jsonPathWithSource;
    }

    /**
     * Checks if the given input string matches the JSONPath format.
     *
     * <p>The JSONPath format is a way to navigate and extract data from JSON documents.
     * It uses a syntax similar to XPath for XML documents. This method attempts to compile
     * the input string as a JSONPath expression using the {@link com.jayway.jsonpath.JsonPath}
     * library. If the compilation succeeds, it means the input string is a valid JSONPath
     * expression.
     *
     * @param input the input string to be checked for JSONPath format validity
     * @return true if the input string is a valid JSONPath expression, false otherwise
     */
    public static boolean isValidJSONPath(String input) {
        if (input == null || input.isBlank()) {
            return false;
        }
        try {
            JsonPath.compile(input); // This will throw an exception if the path is invalid
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static JsonObject getJsonObjectFromString(String jsonString) {
        if (jsonString == null || jsonString.isBlank()) {
            throw new IllegalArgumentException("Json cannot be null or empty");
        }

        return JsonParser.parseString(jsonString).getAsJsonObject();
    }

    /**
     * Checks if a specified JSON path exists within a given JSON object.
     *
     * This method attempts to read the value at the specified path in the JSON object.
     * If the path exists, it returns true. If a PathNotFoundException is thrown,
     * indicating that the path does not exist, it returns false.
     *
     * @param json The JSON object to check. This can be a Map, List, or any object
     *             that JsonPath can parse.
     * @param path The JSON path to check for existence. This should be a valid
     *             JsonPath expression (e.g., "$.store.book[0].title").
     * @return true if the path exists in the JSON object, false otherwise.
     * @throws IllegalArgumentException if the json object is null or if the path is null or empty.
     */
    public static boolean pathExists(Object json, String path) {
        if (json == null) {
            throw new IllegalArgumentException("JSON object cannot be null");
        }
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("Path cannot be null or empty");
        }
        if (!isValidJSONPath(path)) {
            throw new IllegalArgumentException("the field path is not a valid json path: " + path);
        }
        try {
            JsonPath.read(json, path);
            return true;
        } catch (PathNotFoundException e) {
            return false;
        }
    }

    /**
     * Prepares nested structures in a JSON object based on the given field path.
     *
     * This method ensures that all intermediate nested objects and arrays exist in the JSON object
     * for a given field path. If any part of the path doesn't exist, it creates new empty objects
     * (HashMaps) or arrays (ArrayLists) for those parts.
     *
     * The method can handle complex paths including both object properties and array indices.
     * For example, it can process paths like "foo.bar[1].baz[0].qux".
     *
     * @param jsonObject The JSON object to be updated. If this is not a Map, a new Map will be created.
     * @param fieldPath The full path of the field, potentially including nested structures and array indices.
     *                  The path can optionally start with "$." which will be ignored if present.
     * @return The updated JSON object with necessary nested structures in place.
     *         If the input was not a Map, returns the newly created Map structure.
     *
     * @throws IllegalArgumentException If the field path is null or not a valid JSON path.
     *
     */
    public static Object prepareNestedStructures(Object jsonObject, String fieldPath) {
        if (fieldPath == null) {
            throw new IllegalArgumentException("The field path is null");
        }
        if (jsonObject == null) {
            throw new IllegalArgumentException("The object is null");
        }
        if (!isValidJSONPath(fieldPath)) {
            throw new IllegalArgumentException("The field path is not a valid JSON path: " + fieldPath);
        }

        String path = fieldPath.startsWith("$.") ? fieldPath.substring(2) : fieldPath;
        String[] pathParts = path.split("(?<!\\\\)\\.");

        Map<String, Object> current = (jsonObject instanceof Map) ? (Map<String, Object>) jsonObject : new HashMap<>();

        for (String part : pathParts) {
            if (part.contains("[")) {
                // Handle array notation
                String[] arrayParts = part.split("\\[");
                String key = arrayParts[0];
                int index = Integer.parseInt(arrayParts[1].replaceAll("\\]", ""));

                if (!current.containsKey(key)) {
                    current.put(key, new ArrayList<>());
                }
                if (!(current.get(key) instanceof List)) {
                    return jsonObject;
                }
                List<Object> list = (List<Object>) current.get(key);
                if (index >= list.size()) {
                    while (list.size() <= index) {
                        list.add(null);
                    }
                    list.set(index, new HashMap<>());
                }
                if (!(list.get(index) instanceof Map)) {
                    return jsonObject;
                }
                current = (Map<String, Object>) list.get(index);
            } else {
                // Handle object notation
                if (!current.containsKey(part)) {
                    current.put(part, new HashMap<>());
                } else if (!(current.get(part) instanceof Map)) {
                    return jsonObject;
                }
                current = (Map<String, Object>) current.get(part);
            }
        }

        return jsonObject;
    }

    public static void validateSchema(String schemaString, String instanceString) {
        try {
            // parse the schema JSON as string
            JsonNode schemaNode = MAPPER.readTree(schemaString);
            Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schemaNode);

            // JSON data to validate
            JsonNode jsonNode = MAPPER.readTree(instanceString);

            // Validate JSON node against the schema
            List<Error> errors = schema.validate(jsonNode);
            if (!errors.isEmpty()) {
                String errorMessage = errors.stream().map(Error::getMessage).collect(Collectors.joining(", "));

                throw new OpenSearchParseException(
                    "Validation failed: " + errorMessage + " for instance: " + instanceString + " with schema: " + schemaString
                );
            }
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Invalid JSON format: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new OpenSearchParseException("Schema validation failed: " + e.getMessage(), e);
        }
    }

    public static String hashString(String input) {
        try {
            // Create a MessageDigest instance for SHA-256
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            // Perform the hashing and get the byte array
            byte[] hashBytes = digest.digest(input.getBytes());

            // Convert the byte array to a Base64 encoded string
            return Base64.getUrlEncoder().encodeToString(hashBytes);

        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Error: Unable to compute hash", e);
        }
    }

    /**
     * Validates a map of fields to ensure that their values only contain allowed characters.
     * <p>
     * Allowed characters are: letters, digits, spaces, underscores (_), hyphens (-), dots (.), and colons (:).
     * If a value does not comply, a validation error is added.
     *
     * @param fields A map where the key is the field name (used for error messages) and the value is the text to validate.
     * @return An {@link ActionRequestValidationException} containing all validation errors, or {@code null} if all fields are valid.
     */
    public static ActionRequestValidationException validateFields(Map<String, FieldDescriptor> fields) {
        ActionRequestValidationException exception = null;

        for (Map.Entry<String, FieldDescriptor> entry : fields.entrySet()) {
            String key = entry.getKey();
            FieldDescriptor descriptor = entry.getValue();
            String value = descriptor.getValue();

            if (descriptor.isRequired()) {
                if (!isSafeText(value)) {
                    String reason = (value == null || value.isBlank()) ? "is required and cannot be null or blank" : SAFE_INPUT_DESCRIPTION;
                    exception = addValidationError(key + " " + reason, exception);
                }
            } else {
                if (value != null && !value.isBlank() && !matchesSafePattern(value)) {
                    exception = addValidationError(key + " " + SAFE_INPUT_DESCRIPTION, exception);
                }
            }
        }

        return exception;
    }

    /**
     * Checks if the input is safe (non-null, non-blank, matches safe character set).
     *
     * @param value The input string to validate
     * @return true if input is safe, false otherwise
     */
    public static boolean isSafeText(String value) {
        return value != null && !value.isBlank() && matchesSafePattern(value);
    }

    // Just checks pattern
    public static boolean matchesSafePattern(String value) {
        return SAFE_INPUT_PATTERN.matcher(value).matches();
    }

    /**
     * Parses a JSON array string into a List of Strings.
     *
     * @param jsonArrayString JSON array string to parse (e.g., "[\"item1\", \"item2\"]")
     * @return List of strings parsed from the JSON array, or an empty list if the input is
     *         null, empty, or invalid JSON
     */
    public static List<String> parseStringArrayToList(String jsonArrayString) {
        if (jsonArrayString == null || jsonArrayString.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            return gson.fromJson(jsonArrayString, TypeToken.getParameterized(List.class, String.class).getType());
        } catch (JsonSyntaxException e) {
            log.error("Failed to parse JSON array string: {}", jsonArrayString, e);
            return Collections.emptyList();
        }
    }

    /**
     * Custom Gson adapter for Double and Float type.
     * Serializes numbers without scientific notation.
     * Writes null for null, NaN, and Infinity values.
     * Deserializes JSON numbers back to Double and Float.
     */
    private static class PlainDoubleAdapter extends TypeAdapter<Double> {
        @Override
        public void write(JsonWriter out, Double value) throws IOException {
            if (value == null || value.isNaN() || value.isInfinite()) {
                out.nullValue();
                return;
            }

            BigDecimal bd = BigDecimal.valueOf(value).stripTrailingZeros();

            out.jsonValue(bd.toPlainString());
        }

        @Override
        public Double read(JsonReader in) throws IOException {
            return in.nextDouble();
        }
    }

    public static class PlainFloatAdapter extends TypeAdapter<Float> {
        @Override
        public void write(JsonWriter out, Float value) throws IOException {
            if (value == null || value.isNaN() || value.isInfinite()) {
                out.nullValue();
                return;
            }

            BigDecimal bd = new BigDecimal(Float.toString(value)).stripTrailingZeros();
            out.jsonValue(bd.toPlainString());
        }

        @Override
        public Float read(JsonReader in) throws IOException {
            double d = in.nextDouble();
            float f = (float) d;
            return f;
        }
    }

    public static String getStringField(JsonObject obj, String fieldName) {
        JsonElement element = obj.get(fieldName);
        return element != null && !element.isJsonNull() ? element.getAsString() : null;
    }

    /**
     * Returns the text of the current element of a string array being parsed. A number or a boolean is read as text,
     * as before. An object, a nested array or null is rejected with an IllegalArgumentException, which is a 400,
     * instead of failing in {@link XContentParser#text()} with a 500.
     *
     * @param parser    parser positioned on an array element
     * @param fieldName name of the array field, for the error message
     * @return the element as text
     */
    public static String arrayElementText(XContentParser parser, String fieldName) throws IOException {
        XContentParser.Token token = parser.currentToken();
        // VALUE_NULL counts as a value token, so reject it, and an embedded object, before the generic check
        if (token == null
            || token == XContentParser.Token.VALUE_NULL
            || token == XContentParser.Token.VALUE_EMBEDDED_OBJECT
            || !token.isValue()) {
            if (token == XContentParser.Token.START_OBJECT || token == XContentParser.Token.START_ARRAY) {
                // Leave the parser after the rejected element, so a caller that catches this can keep parsing
                parser.skipChildren();
            }
            throw new IllegalArgumentException("[" + fieldName + "] must contain only string values, found " + token);
        }
        return parser.text();
    }
}

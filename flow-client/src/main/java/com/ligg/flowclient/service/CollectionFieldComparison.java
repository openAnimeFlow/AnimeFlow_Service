package com.ligg.flowclient.service;

import tools.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.Objects;
import java.util.regex.Pattern;

/** Bangumi 可能重新排列标签；标签顺序不属于收藏内容的一部分。 */
final class CollectionFieldComparison {
    private static final Pattern SUPPLEMENTARY_CHARACTERS = Pattern.compile("[\\x{10000}-\\x{10FFFF}]");

    private CollectionFieldComparison() {}

    /** 只在确认写入结果时接受 Bangumi 对评论字符的替换。 */
    static boolean matchesWriteResult(String field, JsonNode expected, JsonNode actual) {
        return !same(field, expected, actual) && (!"comment".equals(field)
                || expected == null || !expected.isString() || actual == null || !actual.isString()
                || !SUPPLEMENTARY_CHARACTERS.matcher(expected.asString()).replaceAll("?").equals(actual.asString()));
    }

    static boolean same(String field, JsonNode expected, JsonNode actual) {
        if ("tags".equals(field) && expected != null && actual != null
                && expected.isArray() && actual.isArray()) {
            var expectedTags = new HashSet<JsonNode>();
            var actualTags = new HashSet<JsonNode>();
            expected.forEach(expectedTags::add);
            actual.forEach(actualTags::add);
            return expectedTags.equals(actualTags);
        }
        return Objects.equals(expected, actual);
    }
}

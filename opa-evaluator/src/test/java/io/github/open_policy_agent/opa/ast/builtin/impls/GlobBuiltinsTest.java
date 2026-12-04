package io.github.open_policy_agent.opa.ast.builtin.impls;

import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobBuiltinsTest {

    private final GlobBuiltins glob = new GlobBuiltins();

    @Test
    void quoteMetaEscapesAsterisk() {
        assertEquals("\\*.github.com", quoteMeta("*.github.com"));
    }

    @Test
    void quoteMetaPreservesNormalText() {
        assertEquals("hello", quoteMeta("hello"));
    }

    @Test
    void quoteMetaEscapesQuestionMark() {
        assertEquals("hello\\?", quoteMeta("hello?"));
    }

    @Test
    void quoteMetaEscapesBrackets() {
        assertEquals("\\[abc\\]", quoteMeta("[abc]"));
    }

    @Test
    void quoteMetaEscapesBraces() {
        assertEquals("\\{cat,dog\\}", quoteMeta("{cat,dog}"));
    }

    @Test
    void quoteMetaEscapesBackslash() {
        assertEquals("a\\\\b", quoteMeta("a\\b"));
    }

    @Test
    void quoteMetaHandlesEmptyString() {
        assertEquals("", quoteMeta(""));
    }

    @Test
    void quoteMetaEscapesMultipleCharacters() {
        assertEquals("a\\*b\\?c", quoteMeta("a*b?c"));
    }

    @Test
    void quoteMetaPreservesNonSpecialCharacters() {
        assertEquals("a.b-c,d!e", quoteMeta("a.b-c,d!e"));
    }

    @Test
    void quoteMetaPreservesUnicode() {
        assertEquals("café\\*", quoteMeta("café*"));
    }

    private String quoteMeta(String input) {
        RegoValue[] args = {
                new RegoString(input)
        };

        return glob.quoteMeta(null, args).getValue();
    }
}
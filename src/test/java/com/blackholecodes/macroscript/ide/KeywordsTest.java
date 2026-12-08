package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.mapping.Mapping.MappingLoader;
import com.blackholecodes.macroscript.parser.Lexer;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The lexer's keywords (also used by the editor) must match the reserved words of the mapping file. */
class KeywordsTest {

    @Test
    void lexerKeywordsAreTheReservedWordsOfTheLanguage() {
        assertEquals(new HashSet<>(MappingLoader.loadDefault().reservedWords()), new HashSet<>(Lexer.keywords()));
    }
}

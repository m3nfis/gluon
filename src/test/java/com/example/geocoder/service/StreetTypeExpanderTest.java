package com.example.geocoder.service;

import com.example.geocoder.service.StreetTypeExpander.Expansion;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StreetTypeExpanderTest {

    private final StreetTypeExpander expander = new StreetTypeExpander(new ObjectMapper(), true);

    @ParameterizedTest
    @CsvSource({
            // Romanian puts the type first, and the clipped forms share no prefix with the word.
            "RO, bd eroilor,        bulevardul eroilor",
            "RO, 'bd. eroilor',     bulevardul eroilor",
            "RO, b-dul eroilor,     bulevardul eroilor",
            "RO, bdul eroilor,      bulevardul eroilor",
            "RO, pta unirii,        piaţa unirii",
            "RO, sos oltenitei,     șoseaua oltenitei",
            "RO, str memorandumului, strada memorandumului",
            // English puts it last.
            "US, washington st,     washington street",
            "US, 5th ave,           5th avenue",
            "US, market st,         market street",
            "CA, yonge st,          yonge street",
            "AU, collins st,        collins street",
            "NG, awolowo rd,        awolowo road",
            "GB, abbey rd,          abbey road",
            // Same abbreviation, different country, different word.
            "RO, st eroilor,        strada eroilor",
            // Countries that reuse a dictionary they do not 'own'.
            "PE, av arequipa,       avenida arequipa",
            "IN, mg rd,             mg road",
            "AE, sheikh zayed rd,   sheikh zayed road",
            // High-value dictionaries the first table omitted.
            "ID, jl sudirman,       jalan sudirman",
            "MY, jln ampang,        jalan ampang",
            "VN, ql 1,              quốc lộ 1",
            "BA, ul titova,         ulica titova",
            // Catalan is no longer an orphan: unique abbrevs still fire after Spanish misses.
            "AD, pg meritxell,      passeig meritxell",
            "ES, pg gracia,         passeig gracia",
    })
    void expandsAbbreviationsInTheLanguageOfTheCountry(String country, String typed, String expected) {
        Expansion expansion = expander.expand(typed, country);

        assertEquals(expected, expansion.query());
        assertTrue(expansion.changed());
    }

    @ParameterizedTest
    @CsvSource({
            // Type word in the wrong position for the language is part of a name, not an abbreviation.
            "US, st johns road",
            "RO, eroilor bd",
            // Nothing to expand.
            "RO, bulevardul eroilor",
            "US, washington street",
            // A lone token is still being typed.
            "RO, bd",
            "US, st",
            // Writing systems this tokenizer cannot apply stay untouched.
            "JP, tokyo st",
            "CN, nanjing rd",
            "TH, sukhumvit rd",
    })
    void leavesEverythingElseAlone(String country, String typed) {
        Expansion expansion = expander.expand(typed, country);

        assertEquals(typed, expansion.query());
        assertFalse(expansion.changed());
        assertNull(expansion.note());
    }

    @Test
    void germanGluesTheTypeOntoTheNameAsACompound() {
        assertEquals("hauptstraße", expander.expand("hauptstr", "DE").query());
        assertEquals("hauptstraße 5", expander.expand("hauptstr. 5", "DE").query());
    }

    @Test
    void compoundNeedsANameInFrontOfTheType() {
        assertEquals("str", expander.expand("str", "DE").query());
    }

    @Test
    void multilingualCountriesTryEachLanguage() {
        assertEquals("boulevard anspach", expander.expand("bd anspach", "BE").query());
        // English is suffix, Malay is prefix: Jln is only in the second dictionary.
        assertEquals("jalan besar", expander.expand("jln besar", "SG").query());
        assertEquals("main street", expander.expand("main st", "ZA").query());
    }

    @Test
    void theNoteExplainsWhatWasRewritten() {
        assertEquals("bd -> bulevardul (ro)", expander.expand("bd eroilor", "RO").note());
    }

    @Test
    void missingCountryOrDisabledExpanderIsANoOp() {
        assertEquals("bd eroilor", expander.expand("bd eroilor", null).query());
        assertEquals("bd eroilor",
                new StreetTypeExpander(new ObjectMapper(), false).expand("bd eroilor", "RO").query());
    }
}

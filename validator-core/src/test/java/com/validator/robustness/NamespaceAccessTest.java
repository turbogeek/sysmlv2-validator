package com.validator.robustness;

import com.validator.parser.SysMLv2ParserFacade;
import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KerML 7.2.5.2 and 7.2.5.4: qualified names that reach a private member or a privately imported one, and
 * public imports at the top of a file. Each rejected case is one the OMG Pilot 0.63.0 reports ("Couldn't resolve
 * reference to Element" or validateImportTopLevelVisibility); each accepted case passes the Pilot.
 */
@DisplayName("KerML namespace visibility the Pilot rejects")
class NamespaceAccessTest {

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String source) {
        return parser.parseString(source.replace("\\n", "\n"), "m.kerml").getSyntaxErrors();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "package R { struct Kid; package Oak { private feature diary : Kid; feature ann : Kid; } feature peek : Kid = Oak::diary; } | 'diary' is private in Oak",
        "package R { struct Kid; package Elm { feature ann : Kid; } package Hall { private import Elm::*; } feature b : Kid = Hall::ann; } | 'ann' is imported privately by Hall",
        "package R { struct Kid; package Elm { feature ann : Kid; } package Hall { private import Elm::ann; } feature b : Kid = Hall::ann; } | 'ann' is imported privately by Hall",
        "package R { struct Kid; package Town { private package Oak { feature ann : Kid; } } feature b : Kid = Town::Oak::ann; } | 'Oak' is private in Town",
        "package R { struct Kid; package Oak { protected feature diary : Kid; } alias D for Oak::diary; } | 'diary' is private in Oak",
        "package R { struct Kid; package Oak { private feature diary : Kid; feature peek : Kid = Oak::diary; } } | 'diary' is private in Oak",
        "package R { struct Kid; package Oak { private feature diary : Kid; package Room { feature d : Kid = Oak::diary; } } } | 'diary' is private in Oak",
        "package R { package Swamp { struct Pump; feature waterTemp : Pump; } package NightWatch { private import KerML::*; public import Swamp::*[@Feature]; } feature p : NightWatch::Pump; } | 'Pump' is left out by the import filter of NightWatch",
        "package R { package Swamp { struct Pump; feature t : Pump; } package Shelf { public import Swamp::*[@KerML::Structure]; } feature p : Swamp::Pump = Shelf::t; } | 't' is left out by the import filter of Shelf",
        "package R { package Elm { struct House; feature ann : House; } package StructsOnly { private import KerML::*; public import Elm::**[@Structure]; } package User { private import StructsOnly::*; feature h : House = ann; } } | an import filter leaves 'ann' out, so the imports of User",
        "package R { package Elm { struct House; feature ann : House; } package Shelf { public import Elm::*[@KerML::Structure]; } package User { private import Shelf::*; feature h : Elm::House = ann; } } | an import filter leaves 'ann' out",
        "package R { package Elm { struct House; feature ann : House; } package Shelf { public import Elm::*[@KerML::Structure]; } package Lobby { public import Shelf::*; } feature h : Elm::House = Lobby::ann; } | 'ann' is left out by the import filter of Lobby",
        "public import ScalarValues::*;\\npackage R { feature x : Real; } | Top level import must be private",
        "protected import ScalarValues::*;\\npackage R { feature x : Real; } | Top level import must be private",
    })
    @DisplayName("One error each")
    void rejected(String source, String message) {
        List<SyntaxError> errors = errors(source);
        assertEquals(1, errors.size(), source + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains(message), errors.toString());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "package A { struct Kid; package Elm { feature ann : Kid; } package Lobby { public import Elm::*; } feature a : Kid = Lobby::ann; }",
        "package A { package Elm { struct House; feature ann : House; } package StructsOnly { private import KerML::*; public import Elm::**[@Structure]; } package User { private import StructsOnly::*; feature h : House; } }",
        "package A { struct Kid; package Elm { feature ann : Kid; } package Lobby { public import Elm::*; } package Mail { private import Lobby::*; feature f : Kid = ann; } feature g : Kid = Lobby::ann; }",
        "package A { package Elm { struct House; feature ann : House; } package Shelf { public import Elm::*[@KerML::Structure]; } package User { private import Shelf::*; feature ann : Elm::House; feature h : Elm::House = ann; } }",
        "package A { package Elm { struct House; feature ann : House; } package Shelf { public import Elm::*[@KerML::Structure]; } package User { private import Shelf::*; private import Elm::ann; feature h : Elm::House = ann; } }",
        "package A { struct Kid; package Oak { feature ann : Kid; } alias OakAnn for Oak::ann; feature f : Kid = OakAnn; feature g : Kid = $::A::Oak::ann; }",
        "private import ScalarValues::*;\\npackage A { feature x : Real; }",
        "package A { struct Kid; package Town { package Oak { feature ann : Kid; } } feature b : Kid = Town::Oak::ann; }",
        "package A { struct Kid; package Oak { private feature diary : Kid; feature peek : Kid = diary; } }",
        "package A { struct Kid; package Elm { feature ann : Kid; } package Hall { private import Elm::*; feature b : Kid = ann; } }",
        "package A { struct Kid; package Hall { private import Somewhere::*; } feature b : Kid = Hall::ann; }",
        "package A { package Swamp { struct Pump; feature waterTemp : Pump; } package NightWatch { private import KerML::*; public import Swamp::*[@Feature]; } feature w : Swamp::Pump = NightWatch::waterTemp; }",
        "package A { package Swamp { struct Pump; feature t : Pump; } package Shelf { public import Swamp::**[@KerML::Structure]; } feature p : Shelf::Pump; }",
    })
    @DisplayName("Names the Pilot resolves (or that this check cannot see into): no error")
    void accepted(String source) {
        assertEquals(List.of(), errors(source), source);
    }
}

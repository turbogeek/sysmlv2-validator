package com.validator.robustness;

import com.validator.parser.SysMLv2ParserFacade;
import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KerML 7.3.2.3: "A type inherits all visible and protected memberships of the general types of its owned
 * specializations." A private member is not inherited, so a specializing type cannot subset or redefine it. Each
 * rejected model is one the OMG Pilot 0.63.0 reports as "Couldn't resolve reference to Feature"; each accepted model
 * passes the Pilot, or fails it for an unrelated reason this check deliberately leaves alone.
 */
@DisplayName("KerML subsetting and redefinition of names a type does not have")
class InheritedNameTest {

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String source, String fileName) {
        return parser.parseString(source, fileName).getSyntaxErrors();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package H { classifier Grandma { private feature dentures; }\n"
            + "classifier Grandkid specializes Grandma { feature t redefines dentures; } }",
        "package H { classifier A { private feature x; } classifier B specializes A;\n"
            + "classifier C specializes B { feature y redefines x; } }",
        "package H { classifier G { private feature dentures; } classifier K :> G { feature t :>> dentures; } }",
        "package H { classifier G { private feature dentures; } classifier K :> G { :>> dentures; } }",
        "package H { classifier G { private feature d; } classifier K specializes G { feature redefines d; } }",
        "package H { classifier G { private feature d; } classifier K specializes G { feature t references d; } }",
        "package H { datatype G { private feature d; } datatype K specializes G { feature t redefines d; } }",
        "package H { private import ScalarValues::*; classifier G { private feature d : String; }\n"
            + "classifier K specializes G { feature t : String redefines d; } }",
    })
    @DisplayName("Private in a general type: one error naming it")
    void privateNotInherited(String source) {
        List<SyntaxError> errors = errors(source, "m.kerml");
        assertEquals(1, errors.size(), source + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains("is private in"), errors.toString());
    }

    @Test
    @DisplayName("A name declared nowhere: one error")
    void noSuchName() {
        List<SyntaxError> errors = errors(
            "package H { classifier G { feature a; } classifier K specializes G { feature b redefines nosuch; } }",
            "m.kerml");
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.get(0).getMessage().contains("No feature named 'nosuch'"), errors.toString());
    }

    @Test
    @DisplayName("The error sits on the target, where the Pilot puts it")
    void position() {
        List<SyntaxError> errors = errors("package H { classifier Grandma { private feature dentures; }\n"
            + "  classifier Grandkid specializes Grandma { feature t redefines dentures; } }", "m.kerml");
        assertEquals(1, errors.size(), errors.toString());
        assertEquals(2, errors.get(0).getLine());
        assertEquals(64, errors.get(0).getCharPositionInLine());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package H { classifier G { protected feature a; } classifier K specializes G { feature b redefines a; } }",
        "package H { classifier G { feature a; } classifier K specializes G { feature b subsets a; } }",
        "package H { classifier K { feature a; feature b subsets a; } }",
        "package H { classifier K { private feature d; feature t subsets d; } }",
        "package H { classifier A { feature x; } classifier B specializes A;\n"
            + "classifier C specializes B { feature y redefines x; } }",
        "package H { feature top; classifier K { feature b subsets top; } }",
        "package H { classifier K { feature b subsets self; } }",
        "package H { classifier G { feature a; alias aa for a; } classifier K specializes G { feature t subsets aa; } }",
        "package H { classifier A { private feature x; } classifier B { feature x; }\n"
            + "classifier C specializes A, B { feature y redefines x; } }",
        "package H { classifier G { feature d; } classifier K specializes G { feature redefines d; :>> d; } }",
        "package H { private import ScalarValues::*;\n"
            + "classifier Grandma { feature name : String; private feature dentures; }\n"
            + "classifier Grandkid specializes Grandma { feature myName redefines name; } }",
    })
    @DisplayName("Accepted by the Pilot: no error")
    void accepted(String source) {
        List<SyntaxError> errors = errors(source, "m.kerml");
        assertTrue(errors.isEmpty(), source + " -> " + errors);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // struct specializes Objects::Object, whose many members this check does not know
        "package H { struct G { private feature d; } struct K specializes G { feature t redefines d; } }",
        // the specialization chain leaves the file
        "package H { classifier K specializes Elsewhere::G { feature t redefines d; } }",
        // a feature-bearing import could supply the name
        "package Lib { feature q; }\npackage H { public import Lib::*; classifier K { feature b subsets q; } }",
        // semantic metadata adds an implicit specialization of Stop (KerML 7.4.13); the Pilot accepts all three
        "package H { classifier Stop { feature clue; }\n"
            + "metaclass <stop> StopMetadata :> Metaobjects::SemanticMetadata { :>> baseType = Stop meta KerML::Classifier; }\n"
            + "#stop classifier Swamp { feature c redefines clue; } }",
        "package H { classifier Stop { feature clue; }\n"
            + "metaclass StopMetadata :> Metaobjects::SemanticMetadata { :>> baseType = Stop meta KerML::Classifier; }\n"
            + "classifier Barn { @StopMetadata; feature c redefines clue; } }",
        "package H { classifier Stop { feature clue; }\n"
            + "metaclass StopMetadata :> Metaobjects::SemanticMetadata { :>> baseType = Stop meta KerML::Classifier; }\n"
            + "classifier Shed { metadata StopMetadata; feature c redefines clue; } }",
    })
    @DisplayName("Out of scope: left alone")
    void outOfScope(String source) {
        List<SyntaxError> errors = errors(source, "m.kerml");
        assertTrue(errors.stream().noneMatch(e -> e.getMessage().contains("is private in")
            || e.getMessage().contains("No feature named")), source + " -> " + errors);
    }

    @Test
    @DisplayName("SysML files are not checked")
    void sysmlNotChecked() {
        List<SyntaxError> errors = errors(
            "package H { part def G { private attribute d; } part def K :> G { attribute t :>> d; } }", "m.sysml");
        assertTrue(errors.stream().noneMatch(e -> e.getMessage().contains("is private in")), errors.toString());
    }
}

package com.validator.robustness;

import com.validator.parser.SysMLv2ParserFacade;
import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SysML v2 keywords in a .kerml file and KerML keywords in a .sysml file. Each rejected model is one the OMG Pilot
 * 0.63.0 reports as a syntax error; each accepted model passes the Pilot.
 */
@DisplayName("Keywords of the other language")
class DialectKeywordTest {

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String source, String fileName) {
        return parser.parseString(source, fileName).getSyntaxErrors();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package P { part def Ferry; }",
        "package P { attribute def Speed; }",
        "package P { struct Ferry { attribute speed; } }",
        "package P { action def Cross; }",
        "package P { private part deck; }",
        "package P { calc def Fare; }",
        "package P { item def Crate; }",
        "package P { port def Gate; }",
        "package P { behavior B { step a; step b; first a then b; } }",
    })
    @DisplayName("SysML v2 words in a .kerml file: one dialect error")
    void sysmlInKerml(String source) {
        List<SyntaxError> errors = errors(source, "m.kerml");
        assertEquals(1, errors.stream().filter(e -> e.getMessage().contains("is SysML v2, not KerML")).count(),
            source + " -> " + errors);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package P { struct Ferry; }",
        "package P { datatype Speed; }",
        "package P { part def Ferry { feature x; } }",
        "package P { behavior Cross; }",
        "package P { function Fare; }",
        "package P { predicate Safe; }",
        "package P { abstract class Trip; }",
        "package P { metaclass Tag; }",
        "package P { action def A { action a; action b; succession a then b; } }",
        "package P { action def A { action a; action b; succession s a then b; } }",
        "package P { part def L; part def H { composite part l : L; } }",
        "package P { part def L; part def H { composite attribute x; } }",
    })
    @DisplayName("KerML words in a .sysml file: one error")
    void kermlInSysml(String source) {
        List<SyntaxError> errors = errors(source, "m.sysml");
        assertEquals(1, errors.size(), source + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains("is KerML, not SysML v2"), errors.toString());
    }

    @org.junit.jupiter.api.Test
    @DisplayName("A named succession with no 'first' in a .kerml file: one error")
    void namedSuccessionNeedsFirst() {
        List<SyntaxError> errors = errors("package P { behavior B { step a; step b; succession s a then b; } }", "m.kerml");
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.get(0).getMessage().contains("needs 'first'"), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package P { struct Ferry { feature speed; } datatype D; behavior B { step s; } }",
        "package P { struct S { feature part; feature state; } }",
        "package P { predicate Q { in item; item == 3 } }",
        "package P { metadata x; }",
        "package P { behavior B { step a; step b; succession first a then b; succession s first a then b; } }",
        "package P { behavior B { step a; step b; succession a then b; } }",
    })
    @DisplayName("KerML files the Pilot parses: no dialect error")
    void kermlAccepted(String source) {
        assertTrue(errors(source, "m.kerml").stream().noneMatch(e -> e.getMessage().contains("not KerML")), source);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package P { part def Ferry { attribute speed; ref item cargo; } action def Cross { action board; } }",
        "package P { attribute def T { attribute type; attribute feature; } }",
        "package P { item def I; constraint def C { in x; x } }",
        "package P { action def A { action a; action b; first a then b; succession first a then b; succession s first a then b; } }",
        "package P { part def L; part def H { ref part l : L; attribute composite; } }",
    })
    @DisplayName("SysML files the Pilot parses: no dialect error")
    void sysmlAccepted(String source) {
        assertTrue(errors(source, "m.sysml").stream().noneMatch(e -> e.getMessage().contains("not SysML")), source);
    }
}

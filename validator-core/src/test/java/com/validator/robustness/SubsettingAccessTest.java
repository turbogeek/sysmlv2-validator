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
 * KerML 8.3.3.3.10 validateSubsettingFeaturingTypes: "The subsettedFeature must be accessible by the
 * subsettingFeature." Each rejected model is one the OMG Pilot 0.63.0 reports as "Must be an accessible feature
 * (use dot notation for nesting)"; each accepted model passes the Pilot.
 */
@DisplayName("KerML subsetting and redefinition of inaccessible features")
class SubsettingAccessTest {

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String source, String fileName) {
        return parser.parseString(source, fileName).getSyntaxErrors();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // a feature in another package redefines a feature of T
        "package P1 { classifier T { feature f; } }\npackage P2 { feature g redefines P1::T::f; }",
        // a classifier that does not specialize T
        "package P1 { classifier T { feature f; } classifier O { feature g redefines T::f; } }",
        // a package-level feature subsets a feature of T
        "package P1 { classifier T { feature f; } feature g subsets T::f; }",
        // only a library supertype
        "package P1 { classifier T { feature f; } classifier O specializes Base::Anything { feature g :>> T::f; } }",
        // a nested classifier is not a specialization of its owner
        "package P1 { classifier T { feature f; classifier Inner { feature g subsets T::f; } } }",
        // typing the feature by T does not make it featured by T
        "package P1 { classifier T { feature f; } feature g : T subsets T::f; }",
        "package P1 { datatype D { feature a; } feature e redefines D::a; }",
        "package P1 { struct S { feature leader; } }\npackage HQ { feature boss redefines P1::S::leader; }",
    })
    @DisplayName("Rejected by the Pilot: one error")
    void rejected(String source) {
        List<SyntaxError> errors = errors(source, "m.kerml");
        assertEquals(1, errors.size(), source + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains("validateSubsettingFeaturingTypes"), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package P1 { classifier T { feature f; } classifier O specializes T { feature g redefines T::f; } }",
        "package P1 { feature f; feature g subsets f; }",
        "package P1 { classifier T { feature f; feature g subsets f; feature h subsets T::f; } }",
        "package P1 { classifier T { feature f; } classifier M specializes T; classifier O specializes M { feature g redefines T::f; } }",
        "package P1 { struct T { feature f; } feature t : T { feature g redefines T::f; } }",
        "package P1 { classifier T { feature f; } feature t : T { feature g redefines f; } }",
        "package P1 { classifier T { feature f; } classifier U { feature x : T; feature y subsets x.f; } }",
        "package P1 { classifier T { feature f; } alias TT for T; classifier O specializes TT { feature g redefines T::f; } }",
        "package A { classifier T { feature f; } }\npackage B { classifier O specializes A::T { feature g redefines A::T::f; } }",
        "package A { classifier T { feature f; } }\npackage B { private import A::*; classifier O specializes T { feature g subsets A::T::f; } }",
        "package A { classifier T { feature f; } classifier O ~ T { feature g subsets T::f; } }",
        "package A { struct T { feature f; } struct O { composite feature t : T { feature g redefines T::f; } } }",
        "package A { classifier T { feature f; } classifier O { feature t : T; feature g subsets T::f featured by T; } }",
        // a supertype declared in another file: cannot be known, so not reported
        "package A { classifier T { feature f; } classifier O specializes Elsewhere::X { feature g redefines T::f; } }",
    })
    @DisplayName("Accepted by the Pilot, or not decidable in one file: no error")
    void accepted(String source) {
        assertEquals(List.of(), errors(source, "m.kerml"), source);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // a feature value names a feature of a type its owner does not specialize
        "package P { struct S { feature third = 2.0; } struct C { feature mark = S::third; } }",
        "package P { struct S { feature third = 2.0; } struct C { feature mark = S::third + 1.0; } }",
        // a package-level feature value
        "package P { struct S { feature third = 2.0; } feature mark = S::third; }",
        // a nested type is not a specialization of its owner
        "package P { struct T { feature f = 1.0; struct Inner { feature g = T::f; } } }",
        // a function result and a parameter default
        "package P { struct S { feature third = 2.0; } function F { in x; return r = S::third; } }",
        "package P { struct S { feature third = 2.0; } function F { in x = S::third; return r = x; } }",
    })
    @DisplayName("Feature values the Pilot rejects (validateConnectorTypeFeaturing): one error")
    void rejectedReferences(String source) {
        List<SyntaxError> errors = errors(source, "m.kerml");
        assertEquals(1, errors.size(), source + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains("validateConnectorTypeFeaturing"), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "package P { struct S { feature third = 2.0; } struct C :> S { feature mark = S::third; } }",
        "package P { struct S { feature third = 2.0; } struct C { feature s : S; feature mark = s.third; } }",
        "package P { struct T { feature f = 1.0; feature g = T::f * 2.0; } struct M :> T; struct O :> M { feature h = T::f; } }",
        "package P { feature f = 1.0; struct C { feature g = P::f; } }",
        "package P { private import ControlFunctions::reduce; struct C { feature g = RealFunctions::sqrt(2.0); feature h = (1, 2)->reduce RealFunctions::'+'; } }",
        // nested in a feature: featuring comes from typing, which the check does not resolve
        "package P { struct S { feature third = 2.0; } struct C { feature m { feature inner = S::third; } } }",
    })
    @DisplayName("Feature values the Pilot accepts, or not decided: no error")
    void acceptedReferences(String source) {
        assertEquals(List.of(), errors(source, "m.kerml"), source);
    }

    @Test
    @DisplayName("Only checked in .kerml files")
    void notCheckedInSysml() {
        String source = "package P1 { classifier T { feature f; } }\npackage P2 { feature g redefines P1::T::f; }";
        assertTrue(errors(source, "m.sysml").stream()
            .noneMatch(e -> e.getMessage().contains("validateSubsettingFeaturingTypes")));
    }
}

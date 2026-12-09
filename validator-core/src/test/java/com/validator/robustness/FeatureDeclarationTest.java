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
 * KerML 7.3.4.2, 7.3.4.4, 7.3.4.6, 7.4.3, 7.4.6 and 7.4.7.2: feature declarations the OMG Pilot 0.63.0 rejects. Each rejected case is one
 * the Pilot reports (syntax error, validateFeatureChainingFeatureNotOne, a linking error, or
 * validateSubsettingUniquenessConformance, validateSubsettingConstantConformance,
 * validateFeaturePortionNotVariable or validateFeatureIsVariable); each accepted case passes the Pilot.
 */
@DisplayName("KerML feature declarations the Pilot rejects")
class FeatureDeclarationTest {

    private static final String LIB = "struct Blade; struct Note;\n"
        + "struct Fan { composite feature blades : Blade [3..5] ordered; }\n"
        + "struct BigFan :> Fan;\n"
        + "struct Choir { feature song : Note [*]; feature hum : Note [*] nonunique; }\n";

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String body) {
        return parser.parseString("package P {\n" + LIB + body + "\n}", "m.kerml").getSyntaxErrors();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "struct C { composite portion feature fan : Fan [1]; }          | both composite and portion",
        "struct C { portion composite feature fan : Fan [1]; }          | both portion and composite",
        "struct C { var const feature fan : Fan [1]; }                  | both var and const",
        "struct C { composite feature fan : Fan [1]; feature f chains fan; } | Cannot have only one chaining feature",
        "struct C { composite feature fan : Fan [1]; feature f chains fan.vanes; } | Couldn't resolve reference to Feature 'vanes'",
        "struct C { feature f chains fun.blades; }                      | Couldn't resolve reference to Feature 'fun'",
        "feature fan : Fan; feature bad chains fan.vanes;               | Couldn't resolve reference to Feature 'vanes'",
        "struct C :> Choir { feature opening : Note [0..4] nonunique :> song; } | cannot be nonunique",
        "struct C { feature s : Note [*]; feature o : Note [*] nonunique subsets s; } | cannot be nonunique",
        "struct C :> Choir { feature redefines song nonunique; }        | cannot be nonunique",
        "struct C { feature o : Note [*] nonunique :> Choir::song; }    | cannot be nonunique",
        "struct C { const feature n : Note; var feature m : Note :> n; } | must be constant",
        "struct C { const feature n : Note; } struct D :> C { var feature :>> n; } | must be constant",
        "struct C { portion var feature p : C [*]; }                    | A portion cannot be variable",
        "struct C { var portion feature p : C [*]; }                    | A portion cannot be variable",
        "struct C { portion const feature p : C [*]; }                  | A portion cannot be variable",
        "datatype R { var feature n : ScalarValues::Real; }             | Must be owned by an occurrence type",
        "var feature n : ScalarValues::Real;                            | Must be owned by an occurrence type",
        "classifier G { var feature n : ScalarValues::Real; }           | Must be owned by an occurrence type",
        "assoc A { end feature a : Note; end feature b : Note; var feature n : Note; } | Must be owned by an occurrence type",
        "behavior M { in f : Note; } behavior Q :> M { out f : Note; }   | compatible direction",
        "behavior M { in f : Note; out g : Note; } behavior Q :> M { in f : Note; in g : Note; } | compatible direction",
        "behavior M { in f : Note; } behavior Q :> M { inout f2 : Note; }  | compatible direction",
        "behavior M; behavior K { composite step a : M; succession a then b; } | Couldn't resolve reference to Feature 'b'",
        "behavior M; behavior K { composite step a : M; succession first a then a.nope; } | Couldn't resolve reference to Feature 'nope'",
        "struct C { feature n : Note [*]; feature k : ScalarValues::Natural = size(n); } | Couldn't resolve reference to Element 'size'",
        "struct C { feature n : Note [*]; feature k : ScalarValues::Natural = size(n); } | CollectionFunctions, SequenceFunctions",
        "private import ScalarValues::*; feature x : Real = Halve(4.0);  | Couldn't resolve reference to Element 'Halve'",
        "private import SequenceFunctions::isEmpty; feature n : Note [*]; feature k = size(n); | Couldn't resolve reference to Element 'size'",
        "function V { in c : Note; return s : Note; return t : Note; }   | Only one return parameter is allowed",
        "function D { in x : ScalarValues::Integer; return : ScalarValues::Integer; x * 2; } | without a final semicolon",
        "predicate E { in n : ScalarValues::Integer; n % 2 == 0; }        | without a final semicolon",
        "assoc Solo { end feature only : Note; }                         | Must have at least two related elements",
        "assoc Empty;                                                    | Must have at least two related elements",
        "assoc T { end feature l : Note; end feature r : Note; } struct K { feature a : Note; feature b : Note; feature c : Note; connector t : T (a, b, c); } | Cannot have more than two ends",
        "assoc T { end feature l : Note; end feature r : Note; } struct E { feature a : Note; } struct O { feature b : Note; } struct K { feature b : Note; connector t : T from E::a to b; } | Must be an accessible feature",
        "interaction Shake;                                              | Must have at least two related elements",
        "struct C { feature n : Note [*]; inv { n->forAll { in x : Note; true } } } | Couldn't resolve reference to Element 'forAll'",
        "struct Dock; struct H { feature d : Dock; connector :Occurrences::InsideOf from Dock to d; } | Couldn't resolve reference to Feature 'Dock'",
        "behavior M; behavior K { composite step a : M; succession a then M; } | 'M' is a type",
        "struct Dock; struct H { feature d : Dock; binding Dock = d; }   | 'Dock' is a type",
        "struct Dk { in feature bay : Note [*]; } struct H { out feature hold : Note [*]; composite feature d : Dk; flow hold to d.bay; } | Cannot identify flow end (use dot notation)",
        "behavior S { composite step load { out c : Note [1]; } composite step sail { in c : Note [1]; } succession flow load.c to sail.cargo; } | Couldn't resolve reference to Feature 'cargo'",
        "behavior C { composite step bump : FeatureReferencingPerformances::  FeatureWritePerformance; } | written without spaces",
        "struct Sh { out feature hold : Note [*]; } struct H { composite feature s : Sh; feature t : Sh; flow of n : Note from s.hold to t.bay; } | Couldn't resolve reference to Feature 'bay'",
    })
    @DisplayName("One error each")
    void rejected(String decl, String message) {
        List<SyntaxError> errors = errors(decl);
        assertEquals(1, errors.size(), decl + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains(message), errors.toString());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "struct C { composite feature fan : Fan [1]; feature f chains fan.blades; }",
        "struct C { composite feature fan : BigFan [1]; feature f : Blade [3..5] chains fan.blades; }",
        "struct C { composite feature fan : Fan [1]; feature s chains fan.startShot; }",
        "feature fan : Fan; feature allBlades chains fan.blades;",
        "struct C { composite var feature fan : Fan [1]; const feature spare : Fan [0..1]; portion feature p : Fan; }",
        "struct C { in var feature fan : Fan; derived abstract composite var feature g : Fan; }",
        "struct C :> Choir { feature o : Note [0..4] nonunique :> hum; }",
        "struct C :> Choir { feature redefines hum nonunique; }",
        "struct C :> Choir { feature o : Note [0..4] :> song; }",
        "struct C { feature readings : ScalarValues::Real [*] ordered nonunique; }",
        "struct C { const feature n : Note; feature m : Note :> n; const feature k : Note :> n; }",
        "struct C { var feature on : ScalarValues::Boolean; portion feature w : C [*] :> timeSlices { const feature redefines on = true; } }",
        "struct C { var feature n : Note; feature opening : Note :> n; }",
        "assoc struct A { end feature a : Note; end feature b : Note; var feature n : Note; }",
        "behavior H { var feature n : Note; } class K { var feature n : Note; }",
        "struct C { portion feature kid : C [1] :> timeSlices; portion feature at10 : C [1] :> snapshots; }",
        "behavior M { in f : Note; out g : Note; } behavior Q :> M { in f2 : Note; }",
        "behavior M { in f : Note; } behavior Q :> M { out g : Note redefines f; }",
        "behavior M; behavior K { composite step a : M; composite step b : M; succession a then b; succession first a then b; }",
        "behavior M; behavior K { composite step a : M; step d : ControlPerformances::DecisionPerformance; succession :> d.outgoingHBLink first d then a; }",
        "behavior M; behavior K { composite step a : M; composite step b : M; succession s first a then b; } behavior K2 :> K { composite step c : M; succession c then a; }",
        "private import SequenceFunctions::*; struct C { feature n : Note [*]; feature k : ScalarValues::Natural = size(n); }",
        "private import SequenceFunctions::size; feature n : Note [*]; feature k = size(n);",
        "struct C { feature n : Note [*]; feature k : ScalarValues::Natural = SequenceFunctions::size(n); }",
        "function Halve { in x : ScalarValues::Real; return : ScalarValues::Real; x / 2 } feature h = Halve(4.0);",
        "predicate IsEven { in n : ScalarValues::Integer; n % 2 == 0 } expr e : IsEven { in n = 10; } feature b = IsEven(3);",
        "function V { in c : Note; return s : Note; } function W :> V { in c : Note; return s2 : Note; }",
        "struct T { feature a : ScalarValues::Integer; inv { a >= 0 } inv false { a > 9 } bool small { a < 3 } }",
        "private import ControlFunctions::forAll; struct C { feature n : Note [*]; inv { n->forAll { in x : Note; true } } }",
        "private import ControlFunctions::*; struct C { feature n : Note [*]; feature m : Note [*] = n->select { in x : Note; true }; }",
        "abstract assoc A { end feature only : Note; }",
        "assoc T { end feature l : Note; end feature r : Note; } assoc T2 :> T;",
        "assoc struct T { end [0..1] feature l : Note; end [0..1] feature r : Note; var feature n : ScalarValues::Natural; }",
        "assoc N { end feature a : Note; end feature b : Note; end feature c : Note; } struct K { feature x : Note; feature y : Note; feature z : Note; connector n : N (x, y, z); }",
        "assoc T { end feature l : Note; end feature r : Note; } struct K { feature a : Note; feature b : Note; connector t : T (l ::> a, r ::> b); connector : T from a to b; binding a = b; }",
        "assoc T { end feature l : Note; end feature r : Note; } struct K { feature a : Note; feature b : Note; struct In { connector t : T from K::a to K::b; } }",
        "struct Dock; struct H { feature Dock : Dock; feature d : Dock; connector :Occurrences::InsideOf from Dock to d; }",
        "behavior B { composite step loop : ControlPerformances::LoopPerformance; }",
        "struct Sh { out feature hold : Note [*]; } struct Dk { in feature bay : Note [*]; } struct H { composite feature s : Sh; composite feature d : Dk; flow s.hold to d.bay; flow f of n : Note from s.hold to d.bay; flow m : Transfers::MessageTransfer from s.hold to d.bay; }",
        "behavior S { composite step load { out c : Note [1]; } composite step sail { in c : Note [1]; } succession flow load.c to sail.c; }",
    })
    @DisplayName("Declarations the Pilot accepts: no error")
    void accepted(String decl) {
        assertEquals(List.of(), errors(decl), decl);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "part def C { composite portion attribute x; }",
    })
    @DisplayName("SysML files are not checked")
    void sysmlNotChecked(String decl) {
        List<SyntaxError> errs = parser.parseString("package P { " + decl + " }", "m.sysml").getSyntaxErrors();
        assertTrue(errs.stream().noneMatch(e -> e.getMessage().contains("both composite and portion")), errs.toString());
    }
}

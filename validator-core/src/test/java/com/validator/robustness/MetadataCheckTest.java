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
 * KerML 7.4.13: metadata features. Each rejected case is one the OMG Pilot 0.63.0 reports
 * (validateMetadataFeatureMetadataNotAbstract, invalidateMetadataFeatureBody, validateMetadataFeatureAnnotatedElement);
 * each accepted case passes the Pilot.
 */
@DisplayName("KerML metadata the Pilot rejects")
class MetadataCheckTest {

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String source) {
        return parser.parseString(source, "m.kerml").getSyntaxErrors();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "package R { struct Costume; struct Heron { @Costume; } } | 'Costume' is not a metaclass",
        "package R { struct Costume; struct Heron; metadata Costume about Heron; } | 'Costume' is not a metaclass",
        "package R { private import ScalarValues::*; metaclass Costume { feature theme : String; } struct Heron { @Costume { colour = \"green\"; } } } | has no feature 'colour'",
        "package R { private import ScalarValues::*; metaclass Costume { feature theme : String; } struct Heron { metadata Costume { redefines colour = \"green\"; } } } | has no feature 'colour'",
        "package R { metaclass DanceStep { subsets annotatedElement : KerML::Behavior; } struct Options { @DanceStep; } } | Cannot annotate Structure",
        "package R { metaclass DanceStep { subsets annotatedElement : KerML::Behavior; } struct Options; metadata DanceStep about Options; } | Cannot annotate Structure",
        "package R { metaclass <dance> DanceStep { subsets annotatedElement : KerML::Behavior; } #dance struct Options; } | Cannot annotate Structure",
        "package R { metaclass <m> M; struct O { #m composite feature f; } } | 'composite' must come before #m",
        "package R { metaclass <m> M; struct O { #m abstract feature f; } } | 'abstract' must come before #m",
        "package R { metaclass <m> M; struct O { #m in feature f; } } | 'in' must come before #m",
        "package R { metaclass <m> M; behavior O { #m var feature f; } } | 'var' must come before #m",
        "package R { metaclass <m> M; struct O { #m end feature f; } } | 'end' must come before #m",
        "package R { metaclass <m> M; struct O { #m derived feature f; } } | 'derived' must come before #m",
        "package R { metaclass <m> M; struct O { #m portion feature f; } } | 'portion' must come before #m",
        "package R { metaclass <m> M; #m abstract struct S; } | 'abstract' must come before #m",
    })
    @DisplayName("One error each")
    void rejected(String source, String message) {
        List<SyntaxError> errors = errors(source);
        assertEquals(1, errors.size(), source + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains(message), errors.toString());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "package A { metaclass Checked; struct Ann { @Checked; } }",
        "package A { private import ScalarValues::*; metaclass Reviewed; struct Recipe { @Reviewed; } feature r : Boolean = Recipe @@ Reviewed; }",
        "package A { private import ScalarValues::*; metaclass Costume { feature theme : String; } struct Heron { @Costume { theme = \"frog\"; } } }",
        "package A { private import ScalarValues::*; metaclass Costume { feature theme : String; } struct Heron { metadata Costume { redefines theme = \"frog\"; } } }",
        "package A { metaclass DanceStep { subsets annotatedElement : KerML::Behavior; subsets annotatedElement : KerML::Step; } behavior Hop { @DanceStep; } }",
        "package A { metaclass <guest> GuestTag; #guest struct Ann; }",
        "package A { metaclass <m> M; struct O { composite #m feature f; abstract #m feature g; in #m feature h; #m #m feature k; } }",
        "package A { metaclass <m> M; abstract #m struct S; }",
        "package A { metaclass Checked; struct Frog; metadata Checked about Frog; }",
        "package A { metaclass Tested; behavior Cornbread { @Tested; } package Box { public import A::*[@Tested]; } }",
        "package A { private import ScalarValues::*; metaclass Base { feature theme : String; } metaclass Costume :> Base; struct Heron { @Costume { theme = \"frog\"; } } }",
    })
    @DisplayName("No errors")
    void accepted(String source) {
        assertEquals(List.of(), errors(source), source);
    }
}

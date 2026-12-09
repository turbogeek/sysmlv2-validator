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
 * SysML v2 metadata defs whose features subset {@code annotatedElement} limit what their metadata may annotate
 * (KerML 7.4.13, validateMetadataFeatureAnnotatedElement). Each rejected case is one the OMG Pilot 0.63.0 reports;
 * each accepted case passes the Pilot.
 */
@DisplayName("SysML metadata on elements its metadata def may not annotate")
class SysmlMetadataAnnotationTest {

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String source) {
        return parser.parseString(source, "m.sysml").getSyntaxErrors();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "package D { metadata def DanceStep { subsets annotatedElement : SysML::ActionUsage; } part def Options { @DanceStep; } } | Cannot annotate PartDefinition",
        "package B { private import Metaobjects::SemanticMetadata; private import Allocations::allocations; metadata def <implements> Implements :> SemanticMetadata { subsets annotatedElement : SysML::AllocationUsage; :>> baseType = allocations meta SysML::AllocationUsage; } #implements part def Imposter; } | Cannot annotate PartDefinition",
        "package B { metadata def <implements> Implements { subsets annotatedElement : SysML::AllocationUsage; } part p { #implements part q; } } | Cannot annotate PartUsage",
        "package B { metadata def Tag { subsets annotatedElement : SysML::PartDefinition; } part def P; attribute def A; metadata Tag about A; } | Cannot annotate AttributeDefinition",
        "package B { metadata def Tag { subsets annotatedElement : KerML::Feature; } part def P { @Tag; } } | Cannot annotate PartDefinition",
        "package B { private import Metaobjects::SemanticMetadata; abstract allocation def Realization; metadata def <realizes> RealizesMeta :> SemanticMetadata { :> annotatedElement : SysML::AllocationDefinition; :>> baseType = Realization meta SysML::AllocationDefinition; } #realizes part def Oops; } | Cannot annotate PartDefinition",
        "package B { metadata def <realizes> RealizesMeta { :> annotatedElement : SysML::AllocationDefinition; } part a; part b; #realizes allocation t allocate a to b; } | Cannot annotate AllocationUsage",
    })
    @DisplayName("One error each")
    void rejected(String source, String message) {
        List<SyntaxError> errors = errors(source);
        assertEquals(1, errors.size(), source + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains(message), errors.toString());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "package A { metadata def DanceStep { subsets annotatedElement : SysML::ActionUsage; } action hop { @DanceStep; } }",
        "package A { metadata def <implements> Implements { subsets annotatedElement : SysML::AllocationUsage; } part a; part b; #implements allocation fine allocate a to b; }",
        "package A { metadata def <implements> Implements { subsets annotatedElement : SysML::ConnectionUsage; } part a; part b; #implements allocation fine allocate a to b; }",
        "package A { metadata def Tag { subsets annotatedElement : SysML::Definition; } part def P { @Tag; } }",
        "package A { metadata def Tag { subsets annotatedElement : KerML::Classifier; } part def P { @Tag; } }",
        "package A { metadata def Tag { subsets annotatedElement : SysML::ItemDefinition; } part def P { @Tag; } }",
        "package A { metadata def Tag { subsets annotatedElement : SysML::Usage; } part def P { part q { @Tag; } } }",
        "package A { metadata def Tag; part def P { @Tag; } }",
        "package A { metadata def <realizes> RealizesMeta { :> annotatedElement : SysML::AllocationDefinition; } part def X; part def Y; #realizes allocation def T { end part x : X; end part y : Y; } }",
    })
    @DisplayName("No error")
    void accepted(String source) {
        assertEquals(List.of(), errors(source), source);
    }
}

package com.validator.semantic.index;

import com.validator.ErrorCodes;
import com.validator.ValidationError;
import com.validator.parser.SysMLv2ParserFacade;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link ConnectorFeaturingChecker} (KerML checkConnectorTypeFeaturing). Every model here was run
 * through the Pilot Implementation 0.63.0: it reports "Must be an accessible feature (use dot notation for
 * nesting)" on the same ends as the reported cases, and nothing on the accepted ones, unless noted.
 */
@DisplayName("Connector featuring checker")
class ConnectorFeaturingCheckerTest {

    private static final SysMLv2ParserFacade PARSER = new SysMLv2ParserFacade();

    /** The parts of the standard library the check follows. */
    private static final String LIBRARY = """
        package Links { assoc Link { end feature a; end feature b; } assoc SelfLink :> Link; }
        package Occurrences {
            assoc HappensLink :> Links::Link;
            assoc HappensBefore :> HappensLink;
            feature happensBeforeLinks : HappensBefore;
        }
        package CauseAndEffect { metaclass <causation> CausationMetadata; metaclass <cause> C; metaclass <effect> E; }
        """;

    @ParameterizedTest
    @ValueSource(strings = {
        "part def Well { action a; action b; connect a to b; }",
        "action def Well { action a; action b; connect a to b; }",
        "part well { action a; action b; connect a to b; }",
        "action well { action a; action b; connect a to b; }",
        "item def Well { action a; action b; connect a to b; }",
        "part def Well { private import CauseAndEffect::*; action a; action b; #causation connect a to b; }",
        "part def Well { action a; action b; connection c connect a to b; }",
        "part def Well { action a; action b; allocate a to b; }",
        "part def Well { action a; action b; allocation al allocate a to b; }",
        "part def Well { action a; action b; connect e1 ::> a to e2 ::> b; }",
        "part def Well { action a; action b; connection { end ::> a; end ::> b; } }",
        "part def Well { action a; action b; connection { end p references a; end q ::> b; } }",
        "part def Well { action 'pull jars'; action b; connect 'pull jars' to b; }",
        // messages and flows are actions
        "occurrence def Log { private import CauseAndEffect::*;"
            + " part a { event occurrence s1; then event occurrence s2; }"
            + " part b { event occurrence r1; then event occurrence r2; }"
            + " message m1 from a.s1 to b.r1; then message m2 from a.s2 to b.r2; #causation connect m1 to m2; }",
        "part def Well { action x { out o; } action y { in i; } flow a from x.o to y.i;"
            + " succession flow b from x.o to y.i; connect a to b; }",
        "part def Base { message a; message b; } part def Well :> Base { connect a to b; }",
        "part def Well { state a; calc b; connect a to b; }",
        "part def Well { analysis a; case b; connect a to b; }",
        "part def Well { use case a; verification b; connect a to b; }",
        "action def Well { merge a; decide b; connect a to b; }",
        "action def Well { fork a; join b; connect a to b; }",
        "part def Well { action a { action x; } action b { action y; } connect a.x to b.y; }",
        "part def Base { action a; action b; } part def Well :> Base { connect a to b; }",
        "part def Base { action a; action b; } part def Well :> Base { action :>> a; connect a to b; }",
        // the reference is resolved outside the connection, so AB's end 'a' does not hide the action
        "connection def AB { end a; end b; } part def Well { action a; action b; connection : AB connect a to b; }",
        "part def Well { action a; action b; connection { end a ::> a; end b ::> b; } }",
        "part def Well { private import CauseAndEffect::*; action a; action b;"
            + " #causation connection { end #cause ::> a; end #effect ::> b; } }",
        "action def Well { first start; then action a; then action b; connect a to b; }"
    })
    @DisplayName("Both ends on composite actions of the same owner are reported")
    void compositeActions(String model) {
        List<ValidationError> found = check(model);
        assertEquals(2, found.size(), model + "\n" + messages(found));
        for (ValidationError e : found) {
            assertEquals(ErrorCodes.SEMANTIC_CONNECTOR_TYPE_FEATURING, e.getErrorCode());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "part def Well { event occurrence a; event occurrence b; connect a to b; }",
        "part def Well { private import CauseAndEffect::*; event occurrence a; event occurrence b;"
            + " #causation connect a to b; }",
        "occurrence def Log { private import CauseAndEffect::*;"
            + " part a { event occurrence s1; then event occurrence s2; } #causation connect a.s1 to a.s2; }",
        "part def Well { message a; message b; ref action ra :> a; ref action rb :> b; connect ra to rb; }",
        "part def Well { message a; message b; ref message ra :> a; ref message rb :> b; connect ra to rb; }",
        "part def Well { message a; message b; first a then b; }",
        "part def Well { occurrence a; part b; connect a to b; }",
        "part def Well { action a; action b; ref action ra :> a; ref action rb :> b; connect ra to rb; }",
        "part def Well { perform action a; perform action b; connect a to b; }",
        "part def Well { exhibit state a; part b; connect a to b; }",
        "action x; action y; part def Well { perform x; perform y; connect x to y; }",
        "use case def Well { include use case a; part b; connect a to b; }",
        "state def Well { entry action a; part b; connect a to b; }",
        "action def Well { in action a; out action b; connect a to b; }",
        "part def Well { constraint a; requirement b; connect a to b; }",
        "part def Well { part x { action a; } part y { action b; } connect x.a to y.b; }",
        // no connector here is time-varying
        "action a; action b; connect a to b;",
        "part def Well { action a; action b; } part w : Well; connect w.a to w.b;",
        "attribute def Well { ref action a; ref action b; connect a to b; }",
        "part def Well { action a; action b; first a then b; }",
        "part def Well { action a; action b; bind a = b; }",
        "part def Well { action a { out x; } action b { in y; } flow a.x to b.y; }",
        "part def Well { action a; action b; connection : Occurrences::HappensBefore connect a to b; }",
        "part def Well { action a; action b; connection :> Occurrences::happensBeforeLinks connect a to b; }",
        // the nearest 'a' is a referential redefinition
        "part def Base { action a; } part def Well :> Base { :>> a; part b; connect a to b; }",
        "part def Base { action a; } part def Mid :> Base { :>> a; } part def Well :> Mid { part b; connect a to b; }"
    })
    @DisplayName("Time-varying ends and connectors that do not vary are accepted")
    void accepted(String model) {
        assertEquals(List.of(), check(model), model);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // the connection's or owner's general does not resolve
        "part def Well { action a; action b; connection : Missing connect a to b; }",
        "part def Well { action a; action b; #missing connect a to b; }",
        "part def Well :> Missing { part b; connect a to b; }",
        // the Pilot follows the keyword's baseType, which this check does not
        "metadata def <hb> H { attribute baseType; } part def Well { action a; action b; #hb connect a to b; }"
    })
    @DisplayName("Nothing is reported when the connector or end is not known for certain")
    void uncertain(String model) {
        assertEquals(List.of(), check(model), model);
    }

    @Test
    @DisplayName("Only the end on the action is reported, at the end, with the rule and the fix")
    void mixedEnds() {
        List<ValidationError> found = check("part def Well {\n  part b;\n  action pull;\n  connect b to pull;\n}");
        assertEquals(1, found.size(), messages(found));
        ValidationError e = found.get(0);
        assertEquals(4, e.getLine());
        assertEquals(15, e.getColumn());
        assertTrue(e.getMessage().contains("'pull'"), e.getMessage());
        assertTrue(e.getMessage().contains("checkConnectorTypeFeaturing"), e.getMessage());
        assertTrue(e.getMessage().contains("ref action pullRef :> pull;"), e.getMessage());
        assertTrue(e.getMessage().contains("event occurrence"), e.getMessage());
    }

    @Test
    @DisplayName("A message is named as such, with its end events as the alternative")
    void messageEnd() {
        List<ValidationError> found = check("part def Well { part b; message m; connect m to b; }");
        assertEquals(1, found.size(), messages(found));
        assertTrue(found.get(0).getMessage().contains("'m' is a message or flow"), messages(found));
        assertTrue(found.get(0).getMessage().contains("connect the events at its ends"), messages(found));
    }

    @Test
    @DisplayName("Each end of an n-ary connection is checked")
    void nary() {
        assertEquals(3, check("part def Well { action a; action b; action c; connect (a, b, c); }").size());
    }

    private static List<ValidationError> check(String source) {
        ModelIndex library = new ModelIndex();
        library.addAll(build(LIBRARY, "library.kerml").getElements());
        ModelIndex index = new ModelIndex(library);
        ModelIndexBuilder.Result built = build(source, "test.sysml");
        index.addAll(built.getElements());
        return ConnectorFeaturingChecker.check(built.getConnectedEnds(), index, "test.sysml");
    }

    private static ModelIndexBuilder.Result build(String source, String file) {
        SysMLv2ParserFacade.ParseResult parsed = PARSER.parseString(source, file);
        assertEquals(List.of(), parsed.getSyntaxErrors().stream()
            .map(e -> e.getLine() + ":" + e.getCharPositionInLine() + " " + e.getMessage()).toList(),
            "the test model must parse: " + source);
        return ModelIndexBuilder.build(parsed.getParseTree(), file, true);
    }

    private static String messages(List<ValidationError> found) {
        StringBuilder sb = new StringBuilder();
        for (ValidationError e : found) {
            sb.append(e.getLine()).append(": ").append(e.getMessage()).append('\n');
        }
        return sb.toString();
    }
}

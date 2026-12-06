package com.validator.semantic.index;

import com.validator.ErrorCodes;
import com.validator.ValidationError;
import com.validator.parser.SysMLv2ParserFacade;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link ConnectorEndChecker}: a connector end's type must conform to the type of the feature it
 * references. CATIA Magic 26xR2 reports the first case as validateReferenceSubsettingTypeConformance
 * (cheat sheet 17, Inside an Interface); the Pilot 0.63.0 reports nothing.
 */
@DisplayName("Connector end checker")
class ConnectorEndCheckerTest {

    private static final SysMLv2ParserFacade PARSER = new SysMLv2ParserFacade();

    private static final String PORTS = """
        package P {
            port def PowerPort;
            port def DataPort { out item alert; }
            port def FridgePlug { port power : PowerPort; port data : DataPort; }
            port def WallSocket { port power : ~PowerPort; port data : ~DataPort; }
            interface def PowerLink { end load : PowerPort; end supply : ~PowerPort; }
        """;

    @Test
    @DisplayName("A conjugated end connected to a port nested in a conjugated port is reported")
    void conjugatedEndToNestedPort() {
        List<ValidationError> found = check(PORTS + """
                interface def SmartPlug {
                    end fridgeSide : FridgePlug;
                    end wallSide : ~FridgePlug;
                    interface power : PowerLink connect fridgeSide.power to wallSide.power;
                }
            }
            """);
        assertEquals(1, found.size(), messages(found));
        ValidationError e = found.get(0);
        assertEquals(ErrorCodes.SEMANTIC_CONNECTOR_END_TYPE_CONFORMANCE, e.getErrorCode());
        assertEquals(10, e.getLine());
        assertTrue(e.getMessage().contains("'supply' of 'PowerLink' (typed '~PowerPort') cannot reference"
            + " 'wallSide.power' (typed 'PowerPort')"), e.getMessage());
    }

    @Test
    @DisplayName("An explicit mirror port definition conforms")
    void mirrorPortDefinition() {
        assertEquals(List.of(), check(PORTS + """
                interface def SmartPlug {
                    end fridgeSide : FridgePlug;
                    end wallSide : WallSocket;
                    interface power : PowerLink connect fridgeSide.power to wallSide.power;
                }
            }
            """));
    }

    @Test
    @DisplayName("A plain end connected to a conjugated port is reported")
    void plainEndToConjugatedPort() {
        List<ValidationError> found = check(PORTS + """
                part def Wall { port socket : ~PowerPort; }
                part def Lamp { port plug : PowerPort; }
                part room {
                    part wall : Wall;
                    part lamp : Lamp;
                    interface : PowerLink connect wall.socket to lamp.plug;
                }
            }
            """);
        assertEquals(2, found.size(), messages(found));
        for (ValidationError e : found) {
            assertEquals(ErrorCodes.SEMANTIC_CONNECTOR_END_TYPE_CONFORMANCE, e.getErrorCode());
        }
    }

    @Test
    @DisplayName("Ends in the right order conform, also through a specialization")
    void rightOrderAndSpecialization() {
        assertEquals(List.of(), check(PORTS + """
                port def FastPowerPort :> PowerPort;
                part def Wall { port socket : ~PowerPort; }
                part def Lamp { port plug : FastPowerPort; }
                part room {
                    part wall : Wall;
                    part lamp : Lamp;
                    interface : PowerLink connect lamp.plug to wall.socket;
                }
            }
            """));
    }

    @Test
    @DisplayName("Unrelated local types are reported; library or unresolved types are not")
    void unrelatedTypes() {
        List<ValidationError> found = check("""
            package Q {
                part def A; part def B; part def C;
                connection def AB { end a : A; end b : B; }
                part def Holder { part x : A; part y : C; part z : Unknown; }
                part h : Holder {
                    connection one : AB connect x to y;
                    connection two : AB connect x to z;
                }
            }
            """);
        assertEquals(1, found.size(), messages(found));
        assertTrue(found.get(0).getMessage().contains("Neither type specializes the other"), messages(found));
    }

    private static List<ValidationError> check(String source) {
        ModelIndex index = new ModelIndex();
        SysMLv2ParserFacade.ParseResult parsed = PARSER.parseString(source, "test.sysml");
        List<String> errors = new ArrayList<>();
        for (SysMLv2ParserFacade.SyntaxError e : parsed.getSyntaxErrors()) {
            errors.add(e.getLine() + ":" + e.getCharPositionInLine() + " " + e.getMessage());
        }
        assertEquals(List.of(), errors, "the test model must parse");
        ModelIndexBuilder.Result built = ModelIndexBuilder.build(parsed.getParseTree(), "test.sysml", true);
        index.addAll(built.getElements());
        return ConnectorEndChecker.check(built.getConnectors(), index, "test.sysml");
    }

    private static String messages(List<ValidationError> found) {
        StringBuilder sb = new StringBuilder();
        for (ValidationError e : found) {
            sb.append(e.getLine()).append(": ").append(e.getMessage()).append('\n');
        }
        return sb.toString();
    }
}

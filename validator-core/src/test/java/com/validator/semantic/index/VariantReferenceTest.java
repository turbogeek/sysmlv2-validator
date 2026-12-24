package com.validator.semantic.index;

import com.validator.ValidationError;
import com.validator.parser.SysMLv2ParserFacade;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A feature value that is only a qualified name ('part :>> heater = heater::coils;') names a member, here a variant
 * of a variation usage. A misspelt variant was not reported; the SysML v2 Pilot Implementation reports "Couldn't
 * resolve reference to Element 'writeName::nope'". The variation may be an unnamed redefinition in the general
 * ('variation part :>> heater { ... }'), whose variants a specialization must still find.
 */
@DisplayName("Variant references in feature values")
class VariantReferenceTest {

    private static final SysMLv2ParserFacade PARSER = new SysMLv2ParserFacade();

    private static final String FAMILY = """
        package T {
            part def Heater;
            part def CoilHeater :> Heater;
            part def PixelHeater :> Heater;
            part def NameOnToast;
            action def Write;
            part def Toaster {
                part heater : Heater;
                part nameFeature : NameOnToast[0..1];
            }
            abstract part family : Toaster {
                variation part :>> nameFeature {
                    variant part bought[1];
                    variant part notBought[0];
                }
                variation part :>> heater {
                    variant part coils : CoilHeater;
                    variant part pixels : PixelHeater;
                }
                variation action writeName : Write {
                    variant action withName : Write;
                    variant action withoutName : Write;
                }
            }
        """;

    @Test
    @DisplayName("Variants that exist are found, through a named variation and through an unnamed redefinition")
    void existingVariants() {
        List<ValidationError> errors = check(FAMILY + """
                part bobs :> family {
                    part :>> nameFeature = nameFeature::bought;
                    part :>> heater = heater::pixels;
                    action :>> writeName = writeName::withName;
                }
            }
            """);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    @DisplayName("A misspelt variant is an unresolved reference")
    void misspeltVariants() {
        List<ValidationError> errors = check(FAMILY + """
                part plain :> family {
                    part :>> heater = heater::noSuchVariant;
                    action :>> writeName = writeName::nope;
                }
            }
            """);
        assertEquals(2, errors.size(), errors.toString());
        String all = errors.toString();
        assertTrue(all.contains("heater::noSuchVariant") && all.contains("writeName::nope"), all);
    }

    @Test
    @DisplayName("Not reported: values that are not a '::' name, or whose first name is not found")
    void otherValues() {
        List<ValidationError> errors = check("""
            package V {
                enum def Color { red; green; }
                part def P { attribute c : Color; attribute n; attribute m; attribute k; }
                part p : P {
                    attribute :>> c = Color::red;
                    attribute :>> n = m;
                    attribute :>> k = fromMetadata::x;
                    attribute :>> m = n + 1;
                }
            }
            """);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    private static List<ValidationError> check(String text) {
        ModelIndexBuilder.Result built = ModelIndexBuilder.build(PARSER.parseString(text, "M.sysml").getParseTree(), "M.sysml", true);
        ModelIndex index = new ModelIndex();
        index.addAll(built.getElements());
        return ReferenceChecker.check(built.getSites(), index, "M.sysml");
    }
}

package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reports a declaration that starts with a keyword of the other language.
 *
 * <p>The lexer and grammar are shared by SysML v2 and KerML, so {@code part def Ferry;} parsed in a .kerml file and
 * {@code struct Ferry;} in a .sysml file. The OMG Pilot Implementation 0.63.0 reports both as syntax errors ("no
 * viable alternative at input"): KerML has no definition and usage keywords ({@code part}, {@code attribute},
 * {@code action}, {@code def} ...; KerML 8.2.2.6 lists its reserved words), and SysML v2 has no KerML declaration
 * keywords ({@code struct}, {@code datatype}, {@code behavior}, {@code feature} ...). Each word below was checked
 * against the Pilot as the first word of a declaration followed by a name.</p>
 *
 * <p>The check is narrow so it never reports a model the Pilot accepts: it looks only at the first word of a
 * declaration (after '{', '}', ';', a visibility or 'abstract', or at the start of the file) when the next token is
 * a name or 'def'.</p>
 */
final class DialectKeywordCheck {

    /** SysML v2 words that start a declaration, with the KerML keyword that says the same thing. */
    private static final Map<String, String> SYSML_ONLY = Map.ofEntries(
        Map.entry("attribute", "datatype (attribute def) or feature (attribute)"),
        Map.entry("part", "struct (part def) or feature (part)"),
        Map.entry("item", "struct (item def) or feature (item)"),
        Map.entry("port", "struct (port def) or feature (port)"),
        Map.entry("ref", "feature"),
        Map.entry("occurrence", "class (occurrence def) or feature (occurrence)"),
        Map.entry("action", "behavior (action def) or step (action)"),
        Map.entry("state", "behavior (state def) or step (state)"),
        Map.entry("calc", "function (calc def) or expr (calc)"),
        Map.entry("constraint", "predicate (constraint def) or bool (constraint)"),
        Map.entry("requirement", "predicate (requirement def) or bool (requirement)"),
        Map.entry("connection", "assoc struct (connection def) or connector (connection)"),
        Map.entry("interface", "assoc struct (interface def) or connector (interface)"),
        Map.entry("allocation", "assoc struct (allocation def) or connector (allocation)"),
        Map.entry("enum", "datatype"),
        Map.entry("individual", "class"),
        Map.entry("snapshot", "feature"),
        Map.entry("timeslice", "feature"),
        Map.entry("event", "feature"),
        Map.entry("perform", "step"),
        Map.entry("exhibit", "step"),
        Map.entry("satisfy", "an invariant (inv)"),
        Map.entry("view", "no keyword"),
        Map.entry("viewpoint", "no keyword"),
        Map.entry("rendering", "no keyword"),
        Map.entry("concern", "no keyword"),
        Map.entry("analysis", "no keyword"),
        Map.entry("verification", "no keyword"),
        Map.entry("use", "no keyword"),
        Map.entry("message", "flow"),
        Map.entry("first", "succession a then b (or succession first a then b)"));

    /** KerML words that start a declaration, with the SysML v2 keyword that says the same thing. */
    private static final Map<String, String> KERML_ONLY = Map.ofEntries(
        Map.entry("datatype", "attribute def"),
        Map.entry("struct", "part def or item def"),
        Map.entry("class", "occurrence def"),
        Map.entry("behavior", "action def"),
        Map.entry("function", "calc def"),
        Map.entry("predicate", "constraint def"),
        Map.entry("assoc", "connection def"),
        Map.entry("metaclass", "metadata def"),
        Map.entry("step", "action"),
        Map.entry("expr", "calc"),
        Map.entry("bool", "constraint"),
        Map.entry("feature", "attribute, part, item or ref"),
        Map.entry("connector", "connection, or connect"),
        Map.entry("classifier", "a definition such as part def"),
        Map.entry("type", "a definition such as part def"),
        Map.entry("interaction", "a flow def or connection def"),
        Map.entry("composite", "part (a part is composite; a ref is not)"));

    private DialectKeywordCheck() {
    }

    /**
     * The declarations in a token stream that start with a keyword of the other language.
     *
     * @param tokens the file's tokens (for a .kerml file, after SysML-only keywords were turned into names)
     * @param kerml  true for a .kerml file, false for a .sysml file
     * @return one error per such declaration, at its first word
     */
    static List<SyntaxError> check(CommonTokenStream tokens, boolean kerml) {
        tokens.fill();
        List<Token> visible = new ArrayList<>();
        for (Token t : tokens.getTokens()) {
            if (t.getChannel() == Token.DEFAULT_CHANNEL && t.getType() != Token.EOF) {
                visible.add(t);
            }
        }
        List<SyntaxError> errors = new ArrayList<>();
        for (int i = 0; i + 1 < visible.size(); i++) {
            Token t = visible.get(i);
            if (kerml && t.getText().equals("succession") && startsDeclaration(visible, i) && namedWithoutFirst(visible, i)) {
                errors.add(new SyntaxError(t.getLine(), t.getCharPositionInLine(),
                    "A named succession needs 'first': write succession s first a then b; (or succession a then b; with no name)"
                        + " (the Pilot reports a syntax error)", "succession"));
                continue;
            }
            if (!kerml && t.getText().equals("succession") && startsDeclaration(visible, i) && kermlSuccession(visible, i)) {
                errors.add(new SyntaxError(t.getLine(), t.getCharPositionInLine(),
                    "'succession a then b' is KerML, not SysML v2. In a .sysml file write first a then b; or succession first a then b;"
                        + " (the Pilot reports a syntax error)", "succession"));
                continue;
            }
            // the lexer reads 'part def', 'action def' ... as one token
            String[] parts = t.getText().trim().split("\\s+");
            boolean defToken = parts.length > 1 && parts[parts.length - 1].equals("def");
            String word = parts[0];
            String other = kerml ? SYSML_ONLY.get(word) : KERML_ONLY.get(word);
            if (other == null || !startsDeclaration(visible, i) || (defToken && !kerml)) {
                continue;
            }
            Token next = visible.get(i + 1);
            boolean nameNext = next.getType() == SysMLv2Lexer.ID || "def".equals(next.getText()) || defToken
                // 'composite part x', 'composite attribute x': any word may follow
                || (word.equals("composite") && next.getText().matches("[A-Za-z_][\\w ]*"));
            if (!nameNext) {
                continue;
            }
            boolean def = defToken || "def".equals(next.getText());
            String phrase = def ? word + " def" : word;
            String message = kerml
                ? "'" + phrase + "' is SysML v2, not KerML. In a .kerml file write " + other
                    + " (KerML 8.2.2.6 lists the KerML reserved words; the Pilot reports a syntax error)"
                : "'" + word + "' is KerML, not SysML v2. In a .sysml file write " + other
                    + " (the Pilot reports a syntax error)";
            errors.add(new SyntaxError(t.getLine(), t.getCharPositionInLine(), message, word));
        }
        return errors;
    }

    /** 'succession a then b' or 'succession s a then b': the KerML form, with no 'first' */
    private static boolean kermlSuccession(List<Token> visible, int i) {
        int j = i + 1;
        if (j < visible.size() && visible.get(j).getType() == SysMLv2Lexer.ID
            && j + 1 < visible.size() && visible.get(j + 1).getType() == SysMLv2Lexer.ID) {
            j++;   // a named succession
        }
        return j + 1 < visible.size() && visible.get(j).getType() == SysMLv2Lexer.ID
            && visible.get(j + 1).getText().equals("then");
    }

    /** 'succession s a then b': a name, then a source with no 'first' (an error in both languages) */
    private static boolean namedWithoutFirst(List<Token> visible, int i) {
        return i + 3 < visible.size() && visible.get(i + 1).getType() == SysMLv2Lexer.ID
            && visible.get(i + 2).getType() == SysMLv2Lexer.ID && visible.get(i + 3).getText().equals("then");
    }

    private static boolean startsDeclaration(List<Token> visible, int i) {
        if (i == 0) {
            return true;
        }
        String prev = visible.get(i - 1).getText();
        return prev.equals("{") || prev.equals("}") || prev.equals(";") || prev.equals("public")
            || prev.equals("private") || prev.equals("protected") || prev.equals("abstract");
    }
}

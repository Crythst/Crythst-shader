package io.mikaple.crythst.shader.lang;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Tokenizer for preprocessed GLSL source. */
public final class GlslLexer {
    public enum Type { IDENT, NUMBER, OP, EOF }

    public record Token(Type type, String text, int line) {
        public boolean is(String value) {
            return text.equals(value);
        }
    }

    private static final Set<String> THREE_CHAR = Set.of("<<=", ">>=");
    private static final Set<String> TWO_CHAR = Set.of(
            "++", "--", "<<", ">>", "<=", ">=", "==", "!=", "&&", "||", "^^",
            "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=");

    private GlslLexer() {
    }

    public static List<Token> lex(String source, String fileName) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int line = 1;
        int length = source.length();
        while (i < length) {
            char c = source.charAt(i);
            if (c == '\n') {
                line++;
                i++;
                continue;
            }
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < length && source.charAt(i + 1) == '/') {
                while (i < length && source.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < length && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < length && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    if (source.charAt(i) == '\n') {
                        line++;
                    }
                    i++;
                }
                i = Math.min(length, i + 2);
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                i++;
                while (i < length && (Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '_')) {
                    i++;
                }
                tokens.add(new Token(Type.IDENT, source.substring(start, i), line));
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < length && Character.isDigit(source.charAt(i + 1)))) {
                int start = i;
                if (c == '0' && i + 1 < length && (source.charAt(i + 1) == 'x' || source.charAt(i + 1) == 'X')) {
                    i += 2;
                    while (i < length && (Character.isDigit(source.charAt(i))
                            || (source.charAt(i) >= 'a' && source.charAt(i) <= 'f')
                            || (source.charAt(i) >= 'A' && source.charAt(i) <= 'F'))) {
                        i++;
                    }
                } else {
                    while (i < length) {
                        char d = source.charAt(i);
                        if (Character.isDigit(d) || d == '.') {
                            i++;
                        } else if ((d == 'e' || d == 'E' || d == 'p' || d == 'P') && i + 1 < length
                                && (Character.isDigit(source.charAt(i + 1))
                                || source.charAt(i + 1) == '+' || source.charAt(i + 1) == '-')) {
                            i += 2;
                        } else {
                            break;
                        }
                    }
                }
                while (i < length && (source.charAt(i) == 'f' || source.charAt(i) == 'F'
                        || source.charAt(i) == 'u' || source.charAt(i) == 'U'
                        || source.charAt(i) == 'l' || source.charAt(i) == 'L')) {
                    i++;
                }
                tokens.add(new Token(Type.NUMBER, source.substring(start, i), line));
                continue;
            }
            String three = i + 3 <= length ? source.substring(i, i + 3) : "";
            if (THREE_CHAR.contains(three)) {
                tokens.add(new Token(Type.OP, three, line));
                i += 3;
                continue;
            }
            String two = i + 2 <= length ? source.substring(i, i + 2) : "";
            if (TWO_CHAR.contains(two)) {
                tokens.add(new Token(Type.OP, two, line));
                i += 2;
                continue;
            }
            tokens.add(new Token(Type.OP, String.valueOf(c), line));
            i++;
        }
        tokens.add(new Token(Type.EOF, "<eof>", line));
        return tokens;
    }
}

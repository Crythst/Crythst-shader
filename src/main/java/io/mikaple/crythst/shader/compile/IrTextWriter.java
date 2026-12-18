package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.ir.IrExpr;
import io.mikaple.crythst.shader.ir.IrFunction;
import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.ir.IrStmt;
import io.mikaple.crythst.shader.ir.IrStruct;
import io.mikaple.crythst.shader.ir.IrUniformBlock;
import io.mikaple.crythst.shader.ir.IrVariable;

/** Writes a canonical, human-readable dump of a shader IR module. */
public final class IrTextWriter {
    private IrTextWriter() {
    }

    public static String write(IrModule module) {
        StringBuilder out = new StringBuilder(2048);
        if (module == null) {
            return "";
        }
        out.append("module ").append(module.name).append(" stage=").append(module.stage)
                .append(" glsl=").append(module.glslVersion).append('\n');
        if (!module.notes.isEmpty()) {
            for (String note : module.notes) {
                out.append("note ").append(note).append('\n');
            }
        }
        if (module.packedUniformBinding >= 0) {
            out.append("packedUniforms binding=").append(module.packedUniformBinding)
                    .append(" size=").append(module.packedUniformSize).append('\n');
        }
        for (IrStruct struct : module.structs) {
            out.append("struct ").append(struct.name()).append(" {\n");
            for (IrStruct.Field field : struct.fields()) {
                out.append("  ").append(field.type).append(' ').append(field.name);
                if (field.offset >= 0) {
                    out.append(" @").append(field.offset);
                }
                out.append('\n');
            }
            out.append("}\n");
        }
        for (IrUniformBlock block : module.uniformBlocks) {
            out.append("uniformBlock ").append(block.blockName()).append(' ')
                    .append(block.instanceName()).append(" binding=").append(block.spirvBinding())
                    .append(" size=").append(block.size()).append(" {\n");
            for (IrStruct.Field field : block.fields()) {
                out.append("  ").append(field.type).append(' ').append(field.name);
                if (field.offset >= 0) {
                    out.append(" @").append(field.offset);
                }
                out.append('\n');
            }
            out.append("}\n");
        }
        for (IrVariable variable : module.globals) {
            out.append("global ").append(variable.kind).append(' ').append(variable.type).append(' ')
                    .append(variable.name);
            if (variable.builtin != null) {
                out.append(" builtin=").append(variable.builtin);
            }
            if (variable.location >= 0) {
                out.append(" location=").append(variable.location);
            }
            if (variable.spirvBinding >= 0) {
                out.append(" binding=").append(variable.spirvBinding);
            }
            if (variable.uniformOffset >= 0) {
                out.append(" offset=").append(variable.uniformOffset);
            }
            if (variable.initializer != null) {
                out.append(" = ").append(expr(variable.initializer));
            }
            out.append('\n');
        }
        for (IrFunction function : module.functions) {
            out.append("function ").append(function.returnType).append(' ').append(function.name)
                    .append('(');
            for (int i = 0; i < function.parameters.size(); i++) {
                if (i > 0) {
                    out.append(", ");
                }
                IrVariable parameter = function.parameters.get(i);
                out.append(parameter.type).append(' ').append(parameter.name);
            }
            out.append(") {\n");
            for (IrStmt statement : function.body) {
                stmt(out, statement, "  ");
            }
            out.append("}\n");
        }
        return out.toString();
    }

    private static void stmt(StringBuilder out, IrStmt statement, String indent) {
        if (statement == null) {
            out.append(indent).append("<null>\n");
            return;
        }
        if (statement instanceof IrStmt.Block block) {
            out.append(indent).append("{\n");
            for (IrStmt child : block.statements) {
                stmt(out, child, indent + "  ");
            }
            out.append(indent).append("}\n");
        } else if (statement instanceof IrStmt.Decl decl) {
            IrVariable variable = decl.variable;
            out.append(indent).append(variable.kind).append(' ').append(variable.type).append(' ')
                    .append(variable.name);
            if (variable.initializer != null) {
                out.append(" = ").append(expr(variable.initializer));
            }
            out.append(";\n");
        } else if (statement instanceof IrStmt.ExprStmt exprStmt) {
            out.append(indent).append(expr(exprStmt.expression)).append(";\n");
        } else if (statement instanceof IrStmt.If ifStmt) {
            out.append(indent).append("if (").append(expr(ifStmt.condition)).append(")\n");
            stmt(out, ifStmt.whenTrue, indent + "  ");
            if (ifStmt.whenFalse != null) {
                out.append(indent).append("else\n");
                stmt(out, ifStmt.whenFalse, indent + "  ");
            }
        } else if (statement instanceof IrStmt.For forStmt) {
            out.append(indent).append("for (");
            out.append(forStmt.init == null ? ";" : inlineStmt(forStmt.init));
            out.append(' ').append(forStmt.condition == null ? "" : expr(forStmt.condition)).append(';');
            out.append(' ').append(forStmt.update == null ? "" : expr(forStmt.update)).append(")\n");
            stmt(out, forStmt.body, indent + "  ");
        } else if (statement instanceof IrStmt.While whileStmt) {
            out.append(indent).append("while (").append(expr(whileStmt.condition)).append(")\n");
            stmt(out, whileStmt.body, indent + "  ");
        } else if (statement instanceof IrStmt.DoWhile doWhile) {
            out.append(indent).append("do\n");
            stmt(out, doWhile.body, indent + "  ");
            out.append(indent).append("while (").append(expr(doWhile.condition)).append(");\n");
        } else if (statement instanceof IrStmt.Switch switchStmt) {
            out.append(indent).append("switch (").append(expr(switchStmt.expression)).append(") {\n");
            for (IrStmt.Case c : switchStmt.cases) {
                out.append(indent).append("  ");
                if (c.isDefault) {
                    out.append("default:\n");
                } else {
                    for (int i = 0; i < c.labels.size(); i++) {
                        if (i > 0) {
                            out.append(", ");
                        }
                        out.append("case ").append(expr(c.labels.get(i))).append(':');
                    }
                    out.append('\n');
                }
                for (IrStmt child : c.statements) {
                    stmt(out, child, indent + "    ");
                }
            }
            out.append(indent).append("}\n");
        } else if (statement instanceof IrStmt.Return ret) {
            out.append(indent).append("return");
            if (ret.expression != null) {
                out.append(' ').append(expr(ret.expression));
            }
            out.append(";\n");
        } else if (statement instanceof IrStmt.Break) {
            out.append(indent).append("break;\n");
        } else if (statement instanceof IrStmt.Continue) {
            out.append(indent).append("continue;\n");
        } else if (statement instanceof IrStmt.Discard) {
            out.append(indent).append("discard;\n");
        } else if (statement instanceof IrStmt.Empty) {
            out.append(indent).append(";\n");
        } else {
            out.append(indent).append("<stmt ").append(statement.getClass().getSimpleName())
                    .append(">\n");
        }
    }

    private static String inlineStmt(IrStmt statement) {
        if (statement instanceof IrStmt.Decl decl) {
            IrVariable variable = decl.variable;
            String text = variable.type + " " + variable.name;
            if (variable.initializer != null) {
                text += " = " + expr(variable.initializer);
            }
            return text;
        }
        if (statement instanceof IrStmt.ExprStmt exprStmt) {
            return expr(exprStmt.expression);
        }
        return statement == null ? "" : statement.getClass().getSimpleName();
    }

    public static String expr(IrExpr expression) {
        if (expression == null) {
            return "<null>";
        }
        if (expression instanceof IrExpr.Literal literal) {
            return switch (literal.kind) {
                case FLOAT -> literal.doubleValue() + "f";
                case BOOL -> Boolean.toString((Boolean) literal.value);
                default -> Long.toString(literal.longValue());
            };
        }
        if (expression instanceof IrExpr.VarRef varRef) {
            return varRef.name;
        }
        if (expression instanceof IrExpr.Unary unary) {
            String op = switch (unary.op) {
                case NEG -> "-";
                case POS -> "+";
                case LOG_NOT -> "!";
                case BIT_NOT -> "~";
                case PRE_INC -> "++";
                case PRE_DEC -> "--";
                case POST_INC -> "post++ ";
                case POST_DEC -> "post-- ";
            };
            return "(" + op + expr(unary.operand) + ")";
        }
        if (expression instanceof IrExpr.Binary binary) {
            return "(" + expr(binary.left) + " " + binary.op + " " + expr(binary.right) + ")";
        }
        if (expression instanceof IrExpr.Ternary ternary) {
            return "(" + expr(ternary.condition) + " ? " + expr(ternary.whenTrue)
                    + " : " + expr(ternary.whenFalse) + ")";
        }
        if (expression instanceof IrExpr.Assign assign) {
            String op = assign.compound == null ? " = " : " " + assign.compound + "= ";
            return "(" + expr(assign.target) + op + expr(assign.value) + ")";
        }
        if (expression instanceof IrExpr.Call call) {
            StringBuilder builder = new StringBuilder();
            builder.append(call.name).append('(');
            for (int i = 0; i < call.arguments.size(); i++) {
                if (i > 0) {
                    builder.append(", ");
                }
                builder.append(expr(call.arguments.get(i)));
            }
            builder.append(')');
            return builder.toString();
        }
        if (expression instanceof IrExpr.Index index) {
            return expr(index.base) + "[" + expr(index.index) + "]";
        }
        if (expression instanceof IrExpr.Member member) {
            return expr(member.base) + "." + member.name;
        }
        if (expression instanceof IrExpr.Sequence sequence) {
            StringBuilder builder = new StringBuilder("(");
            for (int i = 0; i < sequence.expressions.size(); i++) {
                if (i > 0) {
                    builder.append(", ");
                }
                builder.append(expr(sequence.expressions.get(i)));
            }
            return builder.append(')').toString();
        }
        if (expression instanceof IrExpr.Aggregate aggregate) {
            StringBuilder builder = new StringBuilder("{");
            for (int i = 0; i < aggregate.elements.size(); i++) {
                if (i > 0) {
                    builder.append(", ");
                }
                builder.append(expr(aggregate.elements.get(i)));
            }
            return builder.append('}').toString();
        }
        return "<expr " + expression.getClass().getSimpleName() + ">";
    }
}

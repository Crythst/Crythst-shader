package io.mikaple.crythst.shader.ir;

import java.util.ArrayList;
import java.util.List;

/** Structured expression tree of the common shader IR. */
public abstract class IrExpr {
    public IrType type;
    public int line;

    protected IrExpr(int line) {
        this.line = line;
    }

    public enum UnaryOp { NEG, POS, LOG_NOT, BIT_NOT, PRE_INC, PRE_DEC, POST_INC, POST_DEC }

    public enum BinaryOp {
        ADD, SUB, MUL, DIV, MOD,
        SHL, SHR,
        LT, LE, GT, GE, EQ, NE,
        BIT_AND, BIT_OR, BIT_XOR,
        LOG_AND, LOG_OR, LOG_XOR
    }

    public static final class Literal extends IrExpr {
        public enum Kind { INT, UINT, FLOAT, BOOL }

        public final Kind kind;
        public final Object value;

        public Literal(int line, Kind kind, Object value) {
            super(line);
            this.kind = kind;
            this.value = value;
            this.type = switch (kind) {
                case INT -> IrType.INT;
                case UINT -> IrType.UINT;
                case FLOAT -> IrType.FLOAT;
                case BOOL -> IrType.BOOL;
            };
        }

        public long longValue() {
            return ((Number) value).longValue();
        }

        public double doubleValue() {
            return ((Number) value).doubleValue();
        }
    }

    public static final class VarRef extends IrExpr {
        public final String name;

        public VarRef(int line, String name) {
            super(line);
            this.name = name;
        }
    }

    public static final class Unary extends IrExpr {
        public final UnaryOp op;
        public final IrExpr operand;

        public Unary(int line, UnaryOp op, IrExpr operand) {
            super(line);
            this.op = op;
            this.operand = operand;
        }
    }

    public static final class Binary extends IrExpr {
        public final BinaryOp op;
        public final IrExpr left;
        public final IrExpr right;

        public Binary(int line, BinaryOp op, IrExpr left, IrExpr right) {
            super(line);
            this.op = op;
            this.left = left;
            this.right = right;
        }
    }

    public static final class Ternary extends IrExpr {
        public final IrExpr condition;
        public final IrExpr whenTrue;
        public final IrExpr whenFalse;

        public Ternary(int line, IrExpr condition, IrExpr whenTrue, IrExpr whenFalse) {
            super(line);
            this.condition = condition;
            this.whenTrue = whenTrue;
            this.whenFalse = whenFalse;
        }
    }

    public static final class Assign extends IrExpr {
        /** Null for plain assignment, otherwise the compound operator. */
        public final BinaryOp compound;
        public final IrExpr target;
        public final IrExpr value;

        public Assign(int line, BinaryOp compound, IrExpr target, IrExpr value) {
            super(line);
            this.compound = compound;
            this.target = target;
            this.value = value;
        }
    }

    public static final class Call extends IrExpr {
        public final String name;
        public final List<IrExpr> arguments;
        /** User function resolved by the semantic analyzer, if any. */
        public io.mikaple.crythst.shader.ir.IrFunction resolvedFunction;
        /** Canonical builtin name after legacy aliases are resolved. */
        public String resolvedBuiltin;

        public Call(int line, String name, List<IrExpr> arguments) {
            super(line);
            this.name = name;
            this.arguments = new ArrayList<>(arguments);
        }
    }

    public static final class Index extends IrExpr {
        public IrExpr base;
        public final IrExpr index;

        public Index(int line, IrExpr base, IrExpr index) {
            super(line);
            this.base = base;
            this.index = index;
        }
    }

    public static final class Member extends IrExpr {
        public final IrExpr base;
        public final String name;

        public Member(int line, IrExpr base, String name) {
            super(line);
            this.base = base;
            this.name = name;
        }
    }

    public static final class Sequence extends IrExpr {
        public final List<IrExpr> expressions;

        public Sequence(int line, List<IrExpr> expressions) {
            super(line);
            this.expressions = new ArrayList<>(expressions);
        }
    }

    /** Brace initializer list: {@code vec3 v = {1.0, 2.0, 3.0};} */
    public static final class Aggregate extends IrExpr {
        public final List<IrExpr> elements;

        public Aggregate(int line, List<IrExpr> elements) {
            super(line);
            this.elements = new ArrayList<>(elements);
        }
    }
}

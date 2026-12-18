package io.mikaple.crythst.shader.ir;

import java.util.ArrayList;
import java.util.List;

/** Structured statement tree of the common shader IR. */
public abstract class IrStmt {
    public int line;

    protected IrStmt(int line) {
        this.line = line;
    }

    public static final class Block extends IrStmt {
        public final List<IrStmt> statements;
        /** False for parser-synthesized declaration groups sharing the outer scope. */
        public final boolean scoped;

        public Block(int line, List<IrStmt> statements) {
            this(line, statements, true);
        }

        public Block(int line, List<IrStmt> statements, boolean scoped) {
            super(line);
            this.statements = new ArrayList<>(statements);
            this.scoped = scoped;
        }
    }

    public static final class Decl extends IrStmt {
        public final IrVariable variable;

        public Decl(int line, IrVariable variable) {
            super(line);
            this.variable = variable;
        }
    }

    public static final class ExprStmt extends IrStmt {
        public final IrExpr expression;

        public ExprStmt(int line, IrExpr expression) {
            super(line);
            this.expression = expression;
        }
    }

    public static final class If extends IrStmt {
        public final IrExpr condition;
        public final IrStmt whenTrue;
        public final IrStmt whenFalse;

        public If(int line, IrExpr condition, IrStmt whenTrue, IrStmt whenFalse) {
            super(line);
            this.condition = condition;
            this.whenTrue = whenTrue;
            this.whenFalse = whenFalse;
        }
    }

    public static final class For extends IrStmt {
        public final IrStmt init;
        public final IrExpr condition;
        public final IrExpr update;
        public final IrStmt body;

        public For(int line, IrStmt init, IrExpr condition, IrExpr update, IrStmt body) {
            super(line);
            this.init = init;
            this.condition = condition;
            this.update = update;
            this.body = body;
        }
    }

    public static final class While extends IrStmt {
        public final IrExpr condition;
        public final IrStmt body;

        public While(int line, IrExpr condition, IrStmt body) {
            super(line);
            this.condition = condition;
            this.body = body;
        }
    }

    public static final class DoWhile extends IrStmt {
        public final IrStmt body;
        public final IrExpr condition;

        public DoWhile(int line, IrStmt body, IrExpr condition) {
            super(line);
            this.body = body;
            this.condition = condition;
        }
    }

    public static final class Case {
        /** Empty means {@code default:}. */
        public final List<IrExpr> labels = new ArrayList<>();
        public final List<IrStmt> statements = new ArrayList<>();
        public boolean isDefault;

        public Case(boolean isDefault) {
            this.isDefault = isDefault;
        }
    }

    public static final class Switch extends IrStmt {
        public final IrExpr expression;
        public final List<Case> cases;

        public Switch(int line, IrExpr expression, List<Case> cases) {
            super(line);
            this.expression = expression;
            this.cases = cases;
        }
    }

    public static final class Return extends IrStmt {
        public final IrExpr expression;

        public Return(int line, IrExpr expression) {
            super(line);
            this.expression = expression;
        }
    }

    public static final class Break extends IrStmt {
        public Break(int line) {
            super(line);
        }
    }

    public static final class Continue extends IrStmt {
        public Continue(int line) {
            super(line);
        }
    }

    public static final class Discard extends IrStmt {
        public Discard(int line) {
            super(line);
        }
    }

    public static final class Empty extends IrStmt {
        public Empty(int line) {
            super(line);
        }
    }
}

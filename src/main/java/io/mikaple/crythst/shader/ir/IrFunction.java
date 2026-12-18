package io.mikaple.crythst.shader.ir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Function definition in the common shader IR. */
public final class IrFunction {
    public final String name;
    public final IrType returnType;
    public final List<IrVariable> parameters = new ArrayList<>();
    public final List<IrStmt> body = new ArrayList<>();
    public int line;

    public IrFunction(String name, IrType returnType) {
        this.name = name;
        this.returnType = returnType;
    }

    public IrVariable addParameter(String paramName, IrType type, IrVariable.Qualifier qualifier) {
        IrVariable variable = new IrVariable(paramName, type, IrVariable.Kind.PARAM);
        if (qualifier != null) {
            variable.qualifiers.add(qualifier);
        }
        parameters.add(variable);
        return variable;
    }

    public List<IrVariable> parameters() {
        return Collections.unmodifiableList(parameters);
    }

    public boolean isEntryPoint() {
        return name.equals("main");
    }

    @Override
    public String toString() {
        return returnType + " " + name + "(" + parameters.size() + " params)";
    }
}

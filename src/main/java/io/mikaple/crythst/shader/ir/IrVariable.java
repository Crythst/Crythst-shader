package io.mikaple.crythst.shader.ir;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** Variable declaration in the IR: global, uniform, input/output, parameter or local. */
public final class IrVariable {
    public enum Kind { GLOBAL, CONSTANT, INPUT, OUTPUT, UNIFORM, SAMPLER, PARAM, LOCAL }

    public enum Qualifier { IN, OUT, INOUT, CONST, FLAT, SMOOTH, NOPERSPECTIVE, CENTROID, INVARIANT }

    public final String name;
    public IrType type;
    public final Kind kind;
    public String builtin;
    public int location = -1;
    public int binding = -1;
    public final Set<Qualifier> qualifiers;
    public IrExpr initializer;
    public int line;
    /** Index of the descriptor binding assigned by the SPIR-V emitter. */
    public int spirvBinding = -1;
    /** For uniforms packed into the generated uniform block: member offset. */
    public int uniformOffset = -1;
    /** Non-null when this variable represents an explicit uniform block instance. */
    public IrUniformBlock uniformBlock;

    public IrVariable(String name, IrType type, Kind kind) {
        this.name = name;
        this.type = type;
        this.kind = kind;
        this.qualifiers = EnumSet.noneOf(Qualifier.class);
    }

    public boolean has(Qualifier qualifier) {
        return qualifiers.contains(qualifier);
    }

    public boolean isUniformLike() {
        return kind == Kind.UNIFORM || kind == Kind.SAMPLER || kind == Kind.CONSTANT;
    }

    public Set<Qualifier> qualifiers() {
        return Collections.unmodifiableSet(qualifiers);
    }

    @Override
    public String toString() {
        return kind + " " + type + " " + name;
    }
}

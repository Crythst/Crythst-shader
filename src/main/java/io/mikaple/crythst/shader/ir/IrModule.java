package io.mikaple.crythst.shader.ir;

import io.mikaple.crythst.shader.pack.ProgramStage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A complete shader module in the vendor-neutral IR. */
public final class IrModule {
    public final String name;
    public final ProgramStage stage;
    public int glslVersion = 120;
    public final List<IrStruct> structs = new ArrayList<>();
    public final List<IrVariable> globals = new ArrayList<>();
    public final List<IrUniformBlock> uniformBlocks = new ArrayList<>();
    public final List<IrFunction> functions = new ArrayList<>();
    public final List<String> notes = new ArrayList<>();
    public final Map<String, IrStruct> structMap = new LinkedHashMap<>();
    public final Map<String, IrType> typedefs = new LinkedHashMap<>();
    /** Binding assigned to the generated packed-uniform UBO, or -1 when unused. */
    public int packedUniformBinding = -1;
    public int packedUniformSize = 0;

    public IrModule(String name, ProgramStage stage) {
        this.name = name;
        this.stage = stage;
    }

    public void addStruct(IrStruct struct) {
        structs.add(struct);
        structMap.put(struct.name(), struct);
    }

    public IrStruct findStruct(String structName) {
        return structMap.get(structName);
    }

    public void addGlobal(IrVariable variable) {
        globals.add(variable);
    }

    public IrVariable findGlobal(String variableName) {
        for (IrVariable variable : globals) {
            if (variable.name.equals(variableName)) {
                return variable;
            }
        }
        return null;
    }

    public IrVariable findInput(String variableName) {
        for (IrVariable variable : globals) {
            if (variable.kind == IrVariable.Kind.INPUT && variable.name.equals(variableName)) {
                return variable;
            }
        }
        return null;
    }

    public IrVariable findOutput(String variableName) {
        for (IrVariable variable : globals) {
            if (variable.kind == IrVariable.Kind.OUTPUT && variable.name.equals(variableName)) {
                return variable;
            }
        }
        return null;
    }

    public void addUniformBlock(IrUniformBlock block) {
        uniformBlocks.add(block);
    }

    public IrUniformBlock findUniformBlockByInstance(String instanceName) {
        for (IrUniformBlock block : uniformBlocks) {
            if (block.instanceName().equals(instanceName)) {
                return block;
            }
        }
        return null;
    }

    public IrFunction findFunction(String functionName) {
        for (IrFunction function : functions) {
            if (function.name.equals(functionName)) {
                return function;
            }
        }
        return null;
    }

    public IrFunction entryPoint() {
        return findFunction("main");
    }

    public List<IrVariable> globalsOfKind(IrVariable.Kind kind) {
        List<IrVariable> result = new ArrayList<>();
        for (IrVariable variable : globals) {
            if (variable.kind == kind) {
                result.add(variable);
            }
        }
        return result;
    }

    public List<IrVariable> uniforms() {
        List<IrVariable> result = new ArrayList<>();
        for (IrVariable variable : globals) {
            if (variable.kind == IrVariable.Kind.UNIFORM) {
                result.add(variable);
            }
        }
        return result;
    }

    public List<IrVariable> samplers() {
        List<IrVariable> result = new ArrayList<>();
        for (IrVariable variable : globals) {
            if (variable.kind == IrVariable.Kind.SAMPLER) {
                result.add(variable);
            }
        }
        return result;
    }

    public List<IrVariable> inputs() {
        return globalsOfKind(IrVariable.Kind.INPUT);
    }

    public List<IrVariable> outputs() {
        return globalsOfKind(IrVariable.Kind.OUTPUT);
    }

    public List<IrVariable> assignableGlobals() {
        return Collections.unmodifiableList(globals);
    }
}

package io.mikaple.crythst.shader.ir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A {@code layout(std140) uniform Block { ... } instance;} declaration. */
public final class IrUniformBlock {
    private final String blockName;
    private final String instanceName;
    private final List<IrStruct.Field> fields = new ArrayList<>();
    private int binding = -1;
    private int spirvBinding = -1;
    private int size;
    private boolean storageBuffer;

    public IrUniformBlock(String blockName, String instanceName) {
        this.blockName = blockName;
        this.instanceName = instanceName == null || instanceName.isBlank() ? blockName : instanceName;
    }

    public String blockName() {
        return blockName;
    }

    public String instanceName() {
        return instanceName;
    }

    public List<IrStruct.Field> fields() {
        return Collections.unmodifiableList(fields);
    }

    public void addField(String name, IrType type) {
        fields.add(new IrStruct.Field(name, type));
    }

    public IrStruct.Field field(String name) {
        for (IrStruct.Field field : fields) {
            if (field.name.equals(name)) {
                return field;
            }
        }
        return null;
    }

    public int binding() {
        return binding;
    }

    public void binding(int binding) {
        this.binding = binding;
    }

    public int spirvBinding() {
        return spirvBinding;
    }

    public void spirvBinding(int spirvBinding) {
        this.spirvBinding = spirvBinding;
    }

    public int size() {
        return size;
    }

    public void size(int size) {
        this.size = size;
    }

    public boolean storageBuffer() {
        return storageBuffer;
    }

    public void storageBuffer(boolean storageBuffer) {
        this.storageBuffer = storageBuffer;
    }

    public IrStruct toStruct() {
        IrStruct struct = new IrStruct(blockName);
        for (IrStruct.Field field : fields) {
            struct.addField(field.name, field.type);
            IrStruct.Field added = struct.field(field.name);
            added.offset = field.offset;
        }
        return struct;
    }
}

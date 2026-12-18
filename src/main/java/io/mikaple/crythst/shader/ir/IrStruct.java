package io.mikaple.crythst.shader.ir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Struct type in the common shader IR. */
public final class IrStruct {
    public static final class Field {
        public final String name;
        public final IrType type;
        /** Byte offset inside a std140 uniform block (filled by the layout pass). */
        public int offset = -1;

        public Field(String name, IrType type) {
            this.name = name;
            this.type = type;
        }
    }

    private final String name;
    private final List<Field> fields = new ArrayList<>();

    public IrStruct(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    public List<Field> fields() {
        return Collections.unmodifiableList(fields);
    }

    public void addField(String fieldName, IrType type) {
        fields.add(new Field(fieldName, type));
    }

    public Field field(String fieldName) {
        for (Field field : fields) {
            if (field.name.equals(fieldName)) {
                return field;
            }
        }
        return null;
    }

    public int indexOf(String fieldName) {
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i).name.equals(fieldName)) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public String toString() {
        return "struct " + name;
    }
}

package io.mikaple.crythst.shader.ir;

import java.util.List;

/** Standard std140 layout calculator used for uniform blocks and the packed UBO. */
public final class Std140Layout {
    private Std140Layout() {
    }

    public static int alignOf(IrType type) {
        if (type.isArray()) {
            int elementAlign = Math.max(16, alignOf(type.withoutArray()));
            return elementAlign;
        }
        if (type.isStruct()) {
            int align = 16;
            for (IrStruct.Field field : type.struct().fields()) {
                align = Math.max(align, alignOf(field.type));
            }
            return align;
        }
        if (type.isMatrix()) {
            return 16;
        }
        switch (type.base()) {
            case FLOAT, INT, UINT, BOOL -> {
                return type.isScalar() ? 4 : vectorAlign(type.rows());
            }
            default -> {
                return 16;
            }
        }
    }

    public static int sizeOf(IrType type) {
        if (type.isArray()) {
            int length = Math.max(0, type.arrayLength());
            return arrayStride(type) * length;
        }
        if (type.isStruct()) {
            int offset = 0;
            int maxAlign = 16;
            for (IrStruct.Field field : type.struct().fields()) {
                int align = alignOf(field.type);
                maxAlign = Math.max(maxAlign, align);
                offset = roundUp(offset, align);
                offset += sizeOf(field.type);
            }
            return roundUp(offset, maxAlign);
        }
        if (type.isMatrix()) {
            return columnStride(type.rows()) * type.columns();
        }
        return switch (type.base()) {
            case FLOAT, INT, UINT, BOOL -> type.isScalar() ? 4 : vectorSize(type.rows());
            default -> 16;
        };
    }

    public static int arrayStride(IrType arrayType) {
        IrType element = arrayType.withoutArray();
        int align = alignOf(element);
        int stride = Math.max(16, align);
        return roundUp(sizeOf(element), stride);
    }

    private static int vectorSize(int rows) {
        return switch (rows) {
            case 1 -> 4;
            case 2 -> 8;
            default -> 16;
        };
    }

    private static int vectorAlign(int rows) {
        return switch (rows) {
            case 1 -> 4;
            case 2 -> 8;
            default -> 16;
        };
    }

    private static int columnStride(int rows) {
        // std140 treats matrices as arrays of column vectors; array stride is
        // rounded up to the nearest multiple of 16.
        return 16;
    }

    public static int roundUp(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }

    /** Assigns offsets to fields returned by {@code fields} and returns block size. */
    public static int layout(List<IrStruct.Field> fields) {
        int offset = 0;
        int maxAlign = 16;
        for (IrStruct.Field field : fields) {
            int align = alignOf(field.type);
            maxAlign = Math.max(maxAlign, align);
            offset = roundUp(offset, align);
            field.offset = offset;
            offset += sizeOf(field.type);
        }
        return roundUp(offset, maxAlign);
    }
}

package funny.semantic;

public enum Type {
    INT("int"), BOOL("bool"), INT_ARRAY("int[]"), TUPLE("tuple"), ERROR("<error>");

    private final String display;
    Type(String display) { 
        this.display = display;
    }
    @Override public String toString() { 
        return display; 
    }

    public static Type fromAnnotation(String annotation) {
        if ("int".equals(annotation)) return INT;
        if ("int[]".equals(annotation)) return INT_ARRAY;
        return ERROR;
    }
}

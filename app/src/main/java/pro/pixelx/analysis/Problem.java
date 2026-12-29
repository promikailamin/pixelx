package pro.pixelx.analysis;

/** One finding. Lines and columns count from 1; column 0 means the whole line. */
public final class Problem {
    public final boolean error;
    public final int line, column;
    public final String message;

    public Problem(boolean error, int line, int column, String message) {
        this.error = error;
        this.line = line;
        this.column = column;
        this.message = message;
    }

    @Override
    public String toString() {
        return (error ? "error " : "warning ") + line + ":" + column + " " + message;
    }
}

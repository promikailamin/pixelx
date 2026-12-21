package pro.pixelx.pipeline;

/** Any failure of a pipeline step. The message is meant to be shown to the user as-is. */
public class BuildException extends Exception {
    public BuildException(String message) {
        super(message);
    }

    public BuildException(String message, Throwable cause) {
        super(message, cause);
    }
}

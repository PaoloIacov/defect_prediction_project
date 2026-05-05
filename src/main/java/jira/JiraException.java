package jira;

/**
 * Eccezione lanciata dal JiraClient in caso di errori di rete,
 * risposte HTTP non-200, o JSON malformati.
 */
public class JiraException extends Exception {

    public JiraException(String message) {
        super(message);
    }

    public JiraException(String message, Throwable cause) {
        super(message, cause);
    }
}

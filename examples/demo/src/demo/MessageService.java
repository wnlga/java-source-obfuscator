package demo;

public class MessageService {
    private final String prefix;

    public MessageService(String prefix) {
        this.prefix = prefix;
    }

    public String buildMessage(String name) {
        String normalizedName = name.trim();
        return prefix + ", " + normalizedName + "!";
    }
}


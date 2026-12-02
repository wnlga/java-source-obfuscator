package demo;

public class DemoApp {
    public static void main(String[] args) {
        MessageService service = new MessageService("Hello");
        System.out.println(service.buildMessage("Java"));
    }
}


package fr.kainovaii.obsinet.app.router;

/**
 * The router could not be read. The message is safe to show to the user.
 */
public class RouterException extends RuntimeException
{
    public RouterException(String message)
    {
        super(message);
    }
}

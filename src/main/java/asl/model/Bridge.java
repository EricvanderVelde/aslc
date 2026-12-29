package asl.model;

import asl.frontend.Frontend;
import java.util.List;

/** Connects two domains: the external events and operations of each of them are handled by the other one. */
public record Bridge(String name, String description, List<Domain> domains, List<EventMapping> events,
                     List<OperationMapping> operations) {

    public record Domain(String key, Model model) {}

    /** Which instance gets the event in the other domain. */
    public enum Receiver {
        /** The event creates it. */
        CREATED,
        /** The event creates it, and it becomes the counterpart of the sender. */
        CREATED_COUNTERPART,
        COUNTERPART,
        SINGLETON,
        /** A find statement gives it. */
        FOUND
    }

    /**
     * @param source    the position in {@code domains} of the domain with the external event; the other one gets the target
     * @param condition an if statement with the condition for sending the event; null if it is always sent
     * @param find      a find statement in the other domain; null unless that gives the receiver
     * @param body      assigns the parameters of the target; those with the same name in both events keep their value
     * @param signature the parameters of both events, as inputs and outputs of the body
     */
    public record EventMapping(int source, Model.Event event, Model.Event target, Receiver receiver, Frontend.Result condition,
                               Frontend.Result find, Frontend.Result body, Model.Operation signature) {}

    /** @param source the position in {@code domains} of the domain that declares the operation; the body runs in the other one */
    public record OperationMapping(int source, Model.Operation operation, Frontend.Result body) {}
}

package com.example.floodmonitor.service;

import com.example.floodmonitor.model.Measurement;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

@Component
public class MeasurementPublisher {

    private final List<Consumer<Measurement>> listeners = new CopyOnWriteArrayList<>();

    public void register(Consumer<Measurement> listener) {
        listeners.add(listener);
    }

    public void unregister(Consumer<Measurement> listener) {
        listeners.remove(listener);
    }

    public void publish(Measurement measurement) {
        for (Consumer<Measurement> listener : listeners) {
            listener.accept(measurement);
        }
    }

    public int getListenerCount() {
        return listeners.size();
    }
}

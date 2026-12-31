package dev.servercore.common;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Optional;

/**
 * JSON with a fixed target type. The JSON text never selects a class, so untrusted input cannot create arbitrary
 * objects.
 */
public final class Json {

    private static final Gson GSON = new GsonBuilder()
            .setStrictness(Strictness.STRICT)
            .disableHtmlEscaping()
            .registerTypeAdapter(Instant.class, new InstantAdapter())
            .registerTypeAdapterFactory(new OptionalAdapterFactory())
            .create();

    private Json() {
    }

    public static String write(Object value) {
        try {
            return GSON.toJson(value);
        } catch (RuntimeException e) {
            throw new ServerCoreException(ErrorCode.INVALID, "Cannot write " + value.getClass().getName() + " as JSON", e);
        }
    }

    /** Parses JSON. The error message contains no part of the input. */
    public static <T> T read(String json, Class<T> type) {
        T value;
        try {
            value = GSON.fromJson(json, type);
        } catch (RuntimeException | StackOverflowError e) {
            // Also covers exceptions thrown by a record constructor that validates its components.
            throw new ServerCoreException(ErrorCode.INVALID, "Invalid JSON for " + type.getName(), e);
        }
        if (value == null) {
            throw new ServerCoreException(ErrorCode.INVALID, "Empty JSON for " + type.getName());
        }
        return value;
    }

    private static final class InstantAdapter extends TypeAdapter<Instant> {

        @Override
        public void write(JsonWriter out, Instant value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(value.toString());
            }
        }

        @Override
        public Instant read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            try {
                return Instant.parse(in.nextString());
            } catch (DateTimeException e) {
                throw new JsonParseException("Invalid timestamp", e);
            }
        }
    }

    /** Writes an empty Optional as null. A missing field is read as null, because Gson cannot see it. */
    private static final class OptionalAdapterFactory implements TypeAdapterFactory {

        @Override
        @SuppressWarnings("unchecked")
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
            if (type.getRawType() != Optional.class) {
                return null;
            }
            Type content = type.getType() instanceof ParameterizedType p ? p.getActualTypeArguments()[0] : Object.class;
            TypeAdapter<Object> delegate = (TypeAdapter<Object>) gson.getAdapter(TypeToken.get(content));
            return (TypeAdapter<T>) new TypeAdapter<Optional<Object>>() {
                @Override
                public void write(JsonWriter out, Optional<Object> value) throws IOException {
                    if (value == null || value.isEmpty()) {
                        // Written even though Gson skips nulls, so that readers get an Optional and not null.
                        boolean serializeNulls = out.getSerializeNulls();
                        out.setSerializeNulls(true);
                        out.nullValue();
                        out.setSerializeNulls(serializeNulls);
                    } else {
                        delegate.write(out, value.get());
                    }
                }

                @Override
                public Optional<Object> read(JsonReader in) throws IOException {
                    if (in.peek() == JsonToken.NULL) {
                        in.nextNull();
                        return Optional.empty();
                    }
                    return Optional.ofNullable(delegate.read(in));
                }
            };
        }
    }
}

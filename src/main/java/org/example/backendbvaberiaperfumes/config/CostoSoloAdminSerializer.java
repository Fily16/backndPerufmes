package org.example.backendbvaberiaperfumes.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;

import java.io.IOException;

/**
 * Costos de proveedor (USD): viajan solo a quien tiene sesion del panel. En una respuesta a un visitante el campo
 * sale null, este donde este anidado (producto suelto, dentro de un pedido, similares...). Fuera de una peticion
 * web (tareas internas) se escribe normal.
 */
public class CostoSoloAdminSerializer extends JsonSerializer<Double> {

    @Override
    public void serialize(Double value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        if (RequestContextHolder.getRequestAttributes() == null || isAdmin()) gen.writeNumber(value);
        else gen.writeNull();
    }

    private static boolean isAdmin() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }
}

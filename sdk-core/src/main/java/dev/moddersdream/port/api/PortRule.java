package dev.moddersdream.port.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface PortRule {
    String from();
    String to();
    String id() default "";
    String description() default "";
    int priority() default 100;
    String sourceNamespace() default "";
    String targetNamespace() default "";
}

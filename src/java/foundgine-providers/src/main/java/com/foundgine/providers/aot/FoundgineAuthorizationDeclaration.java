package com.foundgine.providers.aot;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a fluent authorization model as an input to the compile-time declaration generator. */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface FoundgineAuthorizationDeclaration {
    String json();
    String generatedName() default "GeneratedAuthorizationDeclaration";
}

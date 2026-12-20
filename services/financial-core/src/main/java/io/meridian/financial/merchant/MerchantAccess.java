package io.meridian.financial.merchant;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface MerchantAccess {
    boolean write() default false;
    boolean admin() default false;
    boolean legacy() default false;
}

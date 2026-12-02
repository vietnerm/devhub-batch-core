package com.devhub.batch.core;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Optional job metadata for the ops console job catalog ("Danh mục Job").
 *
 * <p>Jobs are plain {@link Runner} subclasses instantiated by reflection from
 * SYS_SCHEDULED_TASKS.BEAN_CLASS — they are not Spring beans, so the catalog
 * scanner (devhub-batch-api JobClassScanner) discovers them by classpath scan
 * and reads this annotation for the display name / description.
 *
 * <pre>
 *   {@code @BatchJob(name = "Đồng bộ đơn hàng", description = "Đồng bộ đơn từ API nguồn vào staging")}
 *   public class DemoSyncOrdersJob extends Runner { ... }
 * </pre>
 *
 * Both attributes are optional: without them the catalog falls back to the
 * class simple name. Subclass annotation lookup walks the class hierarchy,
 * so subclasses inherit the base class metadata.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface BatchJob {

    /** Short display name shown on the catalog page (Vietnamese welcome). Empty → simple name. */
    String name() default "";

    /** What the job does — one or two sentences for the ops team. */
    String description() default "";
}

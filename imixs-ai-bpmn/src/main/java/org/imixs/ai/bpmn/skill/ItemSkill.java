package org.imixs.ai.bpmn.skill;

/**
 * Represents a single input field from a workflow form definition
 * (&lt;imixs-form&gt;).
 * <p>
 * All values are stored as raw values exactly as defined in the form definition
 * (no trimming, no type mapping). Consumers are responsible for any
 * interpretation or formatting, e.g. mapping the form type to an LLM data type.
 * <p>
 * The 'readonly' flag holds the effective value, already resolved according to
 * the cascading rule of the Imixs Form Specification (item-level attribute
 * overrides the enclosing section's default).
 */
public class ItemSkill {

    private final String name;
    private final String type;
    private final String label;
    private final String description;
    private final String options;
    private final boolean required;
    private final boolean readonly;

    /**
     * Creates an ItemSkill with the basic attributes only. Kept for backward
     * compatibility - description and options are empty, readonly is false.
     */
    public ItemSkill(String name, String type, String label, boolean required) {
        this(name, type, label, "", "", required, false);
    }

    /**
     * Creates an ItemSkill with all supported attributes.
     *
     * @param name        the item name (e.g. "invoice.total")
     * @param type        the raw Imixs form input type (e.g. "currency")
     * @param label       the raw UI label
     * @param description the optional LLM extraction hint (may be empty)
     * @param options     the raw 'options' attribute for select-type items (may be
     *                    empty)
     * @param required    whether the field is mandatory
     * @param readonly    the effective (cascaded) readonly state
     */
    public ItemSkill(String name, String type, String label, String description, String options,
            boolean required, boolean readonly) {
        this.name = name;
        this.type = type;
        this.label = label;
        this.description = description;
        this.options = options;
        this.required = required;
        this.readonly = readonly;
    }

    public String getName() {
        return name;
    }

    public String getType() {
        return type;
    }

    public String getLabel() {
        return label;
    }

    public String getDescription() {
        return description;
    }

    public String getOptions() {
        return options;
    }

    public boolean isRequired() {
        return required;
    }

    public boolean isReadonly() {
        return readonly;
    }
}
package com.bivrotha;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One entry of the {@code sizes} preference (PF-72): a size in one garment domain. At most 100
 * entries, none twice. {@code domain} is shoes (or footwear), tops, bottoms, dresses or outerwear;
 * {@code value} is the size as written in its system (1 to 32 characters); {@code system} is us, uk,
 * eu, fr, it, jp, au, intl, alpha, cm, in or mondopoint (null: the catalog's or org's system is
 * assumed); {@code scale} is mens, womens, kids or unisex. {@code width} and {@code length} are kept,
 * not compared.
 */
public final class SizeEntry {
    public final String domain;
    public final String value;
    public final String system;
    public final String scale;
    public final String width;
    public final String length;

    public SizeEntry(String domain, String value, String system, String scale, String width, String length) {
        this.domain = domain;
        this.value = value;
        this.system = system;
        this.scale = scale;
        this.width = width;
        this.length = length;
    }

    public SizeEntry(String domain, String value) {
        this(domain, value, null, null, null, null);
    }

    /** The wire form of the entry; unset parts are left out. */
    public Map<String, Object> toMap() {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("domain", domain);
        o.put("value", value);
        if (system != null) o.put("system", system);
        if (scale != null) o.put("scale", scale);
        if (width != null) o.put("width", width);
        if (length != null) o.put("length", length);
        return o;
    }
}

/**
 * Resolvers in their fixed order (PROJ-6): every artifact a request pins is loaded and verified
 * before off-core evaluates, from supplied files, the policy store (trust policies only), the
 * in-memory cache, the OFC, mirrors and {@code id} locations, with the limits of Section 13 and a
 * resolution record. Every network read goes through the {@code fetch} package.
 */
@NullMarked
package org.openfitnessframework.off.evaluator.resolve;

import org.jspecify.annotations.NullMarked;

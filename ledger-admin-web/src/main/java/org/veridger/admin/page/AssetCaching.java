// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The build names each file in its {@code assets} folder after the content of the file, so a browser may keep one without asking
 * again, and so may a shared cache: the file is the same for everyone. A script, a style sheet or a picture goes in the
 * compressed form that the build wrote beside it. The other static files keep their names from build to build and are cached
 * as {@code spring.web.resources.cache} says.
 */
@Component
class AssetCaching implements WebMvcConfigurer {

    private static final String ASSETS = PageAssets.FOLDER + "assets/";

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(ASSETS + "**")
                .addResourceLocations("classpath:/static" + ASSETS)
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                // without the cache of the chain, which takes a coding refused with q=0 for one that is taken
                .resourceChain(false)
                .addResolver(new AcceptedEncodingResolver());
    }
}

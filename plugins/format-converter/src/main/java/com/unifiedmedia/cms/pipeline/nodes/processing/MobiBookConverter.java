package com.unifiedmedia.cms.pipeline.nodes.processing;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.pf4j.Extension;
@Extension public final class MobiBookConverter extends CalibreBookConverter {
    @Override public MediaFormat outputFormat(){return MediaFormat.MOBI;}
}

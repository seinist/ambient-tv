/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Actual coded single-picture Annex B fixtures. No MediaCodec or pixel readback.
 */
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include "libavcodec/avcodec.h"
#include "libavutil/mem.h"
#include "ambient_mc_woven_cbs.h"

int main(int argc,char **argv)
{
    assert(argc==4);
    bool hevc=!strcmp(argv[1],"hevc");
    enum AVCodecID codec=hevc?AV_CODEC_ID_HEVC:AV_CODEC_ID_H264;
    FILE *f=fopen(argv[2],"rb");assert(f);
    assert(!fseek(f,0,SEEK_END));long n=ftell(f);
    assert(n>0 && n<1024*1024 && !fseek(f,0,SEEK_SET));
    uint8_t *buf=av_mallocz(n+AV_INPUT_BUFFER_PADDING_SIZE);assert(buf);
    assert(fread(buf,1,n,f)==(size_t)n);fclose(f);
    assert(ambient_woven_annexb_picture(buf,n,hevc));
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=codec;ctx->pkt_timebase=(AVRational){1,1000};
    CodedBitstreamContext *cbs=NULL;assert(!ff_cbs_init(&cbs,codec,ctx));
    AVPacket pkt={.data=buf,.size=n};
    struct ambient_woven_identity id={0};
    assert(ambient_woven_cbs_picture(cbs,&pkt,hevc,&id) && !id.field);
    ff_cbs_close(&cbs);
    AVCodecParserContext *parser=av_parser_init(codec);assert(parser);
    parser->flags|=PARSER_FLAG_COMPLETE_FRAMES|AMBIENT_WOVEN_PARSER_FLAG;
    parser->field_order=AV_FIELD_UNKNOWN;parser->picture_structure=AV_PICTURE_STRUCTURE_UNKNOWN;
    parser->repeat_pict=-1;
    uint8_t *out=NULL;int size=0;
    assert(av_parser_parse2(parser,ctx,&out,&size,buf,n,40,0,0)==n && out && size==n);
    bool qualified=parser->picture_structure==AV_PICTURE_STRUCTURE_FRAME &&
        parser->repeat_pict==1 && parser->format==AV_PIX_FMT_YUV420P &&
        parser->width==128 && parser->height==96 &&
        (parser->field_order==AV_FIELD_TT||parser->field_order==AV_FIELD_BB);
    if(argv[3][0]=='N')assert(!qualified);
    else{
        assert(qualified);
        assert(parser->field_order==(argv[3][0]=='T'?AV_FIELD_TT:AV_FIELD_BB));
    }
    av_parser_close(parser);avcodec_free_context(&ctx);av_free(buf);
    puts("coded woven parser fixture passed");
}

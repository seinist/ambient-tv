#include "hdr10plus_spatial_geometry.h"
#include <assert.h>
/* Compare the admission path against the original per-window validation
 * order. Standalone factor validation remains independent of scene admission. */
static bool reference_spatial_supported(const struct ambient_hdrplus *m,
    unsigned width, unsigned height, struct ambient_hdrplus_mask masks[2], bool *layering)
{
    if (!m || !masks || !layering || m->window_count<1 || m->window_count>3 ||
        !isfinite(m->target_nits) || m->target_nits<0.f || m->target_nits>10000.f) return false;
    memset(masks,0,2*sizeof(*masks));
    *layering=m->window_count>1 && m->windows[1].geometry.overlap==1;
    for (unsigned i=0;i<m->window_count;++i) {
        const struct ambient_hdrplus_window *w=&m->windows[i];
        // A missing authored OOTF uses scene-statistics-based mapping.
        float source_factor,target_factor;
        if (!ambient_hdrplus_grid_factor(&m->mastering_grid,w,&source_factor) ||
            !ambient_hdrplus_grid_factor(&m->targeted_grid,w,&target_factor) ||
            (w->saturation_mapping && w->saturation_weight>63) ||
            ambient_hdrplus_normalization_nits(m,w)<=0.f) return false;
        if(w->tone_mapping && !ambient_hdrplus_usable_curve(w,m->target_nits))return false;
        if (i && !ambient_hdrplus_mask_init(&masks[i-1],&w->geometry,width,height))
            return false;
    }
    // SMPTE ST 2094-40:2020 section 6.7.1: overlapping selectors must
    // use the same mode. Different modes are legal for disjoint selected
    // pixels; AABB-only rejection incorrectly excluded rotated windows.
    if(m->window_count==3 && m->windows[1].geometry.overlap!=m->windows[2].geometry.overlap &&
        !ambient_hdrplus_masks_disjoint(masks))return false;
    return true;
}

static bool reference_curve_key_equal(const struct ambient_hdrplus *a,
    const struct ambient_hdrplus *b)
{
    if (!a || !b || a->window_count<1 || a->window_count>3 ||
        a->window_count != b->window_count || a->target_nits != b->target_nits)
        return false;
    for (unsigned i=0; i<a->window_count; ++i) {
        const struct ambient_hdrplus_window *x=&a->windows[i], *y=&b->windows[i];
        float xp=ambient_hdrplus_normalization_nits(a,x);
        float yp=ambient_hdrplus_normalization_nits(b,y);
        float am,at,bm,bt;
        if (!ambient_hdrplus_grid_factor(&a->mastering_grid,x,&am) ||
            !ambient_hdrplus_grid_factor(&a->targeted_grid,x,&at) ||
            !ambient_hdrplus_grid_factor(&b->mastering_grid,y,&bm) ||
            !ambient_hdrplus_grid_factor(&b->targeted_grid,y,&bt) || am!=bm || at!=bt)
            return false;
        if (xp!=yp || x->tone_mapping!=y->tone_mapping || x->average!=y->average || x->knee_x!=y->knee_x ||
            x->knee_y!=y->knee_y || x->anchor_count!=y->anchor_count ||
            x->anchor_count>15)
            return false;
        for (unsigned j=0; j<x->anchor_count; ++j)
            if (x->anchors[j]!=y->anchors[j]) return false;
    }
    return true;
}

static uint32_t grid_rng=613;
static uint32_t grid_random(void)
{
    grid_rng^=grid_rng<<13;grid_rng^=grid_rng>>17;grid_rng^=grid_rng<<5;
    return grid_rng;
}
static void test_shared_grid_admission(void)
{
    for(unsigned trial=0;trial<4096;trial++){
        struct ambient_hdrplus m={.window_count=1+trial%3,.target_nits=1000};
        struct ambient_hdrplus_grid *grids[]={&m.mastering_grid,&m.targeted_grid};
        for(unsigned k=0;k<2;k++){
            struct ambient_hdrplus_grid *g=grids[k];
            g->rows=2+grid_random()%24;g->cols=2+grid_random()%24;
            for(unsigned i=0;i<25;i++)for(unsigned j=0;j<25;j++)
                g->values[i][j]=grid_random()%16;
            if(trial%13==0)g->rows=g->cols=0;
            if(trial%17==0)g->rows=26;
            if(trial%19==0)g->values[0][0]=16;
            if(trial%23==0)memset(g->values,0,sizeof(g->values));
        }
        for(unsigned i=0;i<m.window_count;i++){
            struct ambient_hdrplus_window *w=&m.windows[i];
            w->maxscl[0]=0.1f;w->fraction=(grid_random()%1001)/1000.f;
            w->average=(grid_random()%1001)/1000.f;
            w->geometry=(struct ambient_hdrplus_geometry){
                .left=0,.top=0,.right=199,.bottom=199,.center_x=100,.center_y=100,
                .semimajor_inner=20,.semimajor_outer=40,.semiminor_outer=20};
            if(trial%29==0)w->fraction=0;
            if(trial%31==0)w->average=NAN;
            if(trial%37==0)w->fraction=INFINITY;
            if(trial%41==0)w->maxscl[0]=0;
            if(trial%43==0)w->saturation_weight=64,w->saturation_mapping=true;
        }
        struct ambient_hdrplus changed=m;
        unsigned wi=grid_random()%m.window_count;
        switch(trial%8){
        case 0: changed.windows[wi].average=0.25f;break;
        case 1: changed.windows[wi].fraction=0.f;break;
        case 2: changed.mastering_grid.values[0][0]=16;break;
        case 3: changed.windows[wi].maxscl[0]=0.2f;break;
        case 4: changed.target_nits=2000;break;
        case 5: changed.windows[wi].knee_x=0.5f;break;
        default: break;
        }
        assert(reference_curve_key_equal(&m,&changed)==ambient_hdrplus_curve_key_equal(&m,&changed));
        struct ambient_hdrplus_factors prepared;
        if(ambient_hdrplus_prepare_factors(&m,&prepared)){
            for(unsigned i=0;i<m.window_count;i++){
                float sm,tm,ss,ts,ps,pt;
                const struct ambient_hdrplus_window *w=&m.windows[i];
                assert(ambient_hdrplus_grid_factor(&m.mastering_grid,w,&sm));
                assert(ambient_hdrplus_grid_factor(&m.targeted_grid,w,&tm));
                assert(sm==prepared.mastering[i] && tm==prepared.targeted[i]);
                assert(ambient_hdrplus_normalization_nits(&m,w)==prepared.normalization[i]);
                assert(ambient_hdrplus_saturation_scales(&m,w,1000,203,&ss,&ts));
                assert(ambient_hdrplus_saturation_scales_prepared(&m,w,1000,203,sm,tm,&ps,&pt));
                assert(ss==ps && ts==pt);
            }
        }
        struct ambient_hdrplus_mask a[2],b[2];bool la,lb;
        bool old=reference_spatial_supported(&m,200,200,a,&la);
        bool now=ambient_hdrplus_spatial_supported(&m,200,200,b,&lb);
        assert(old==now);
        if(now){
            assert(la==lb);
            for(unsigned i=0;i<2;i++){
                for(unsigned j=0;j<4;j++){
                    assert(a[i].rect[j]==b[i].rect[j]);
                    assert(a[i].ellipse[j]==b[i].ellipse[j]);
                    assert(a[i].rotation[j]==b[i].rotation[j]);
                }
                for(unsigned j=0;j<2;j++){
                    assert(a[i].scan_axes[j]==b[i].scan_axes[j]);
                    assert(a[i].scan_rotation[j]==b[i].scan_rotation[j]);
                }
            }
        }
    }
    // Even when FBP is unavailable, every authored cell must be legal.
    struct ambient_hdrplus_grid g={.rows=25,.cols=25};
    struct ambient_hdrplus_window w={.fraction=0,.average=0.5f};
    float factor=0;
    assert(ambient_hdrplus_grid_factor(&g,&w,&factor)&&factor==1.f);
    g.values[24][24]=16;
    assert(!ambient_hdrplus_grid_factor(&g,&w,&factor));
    g.rows=24; // Outside the active grid must not be read.
    assert(ambient_hdrplus_grid_factor(&g,&w,&factor)&&factor==1.f);
}

int main(void) {
    test_shared_grid_admission();
    // Independent analytic vectors for equations 3-5 of ST2094-40.
    struct ambient_hdrplus_window curve={.tone_mapping=true,.knee_x=0.f,
        .knee_y=0.25f,.anchor_count=1,.anchors={0.25f}};
    // B2(0.5)=2*0.5*0.5*0.25+0.25=0.375.
    assert(fabsf(ambient_hdrplus_bezier(&curve,0.f)-0.25f)<1e-6f);
    assert(fabsf(ambient_hdrplus_bezier(&curve,0.5f)-0.53125f)<1e-6f);
    assert(ambient_hdrplus_bezier(&curve,1.f)==1.f);
    curve.knee_x=1.f;
    assert(fabsf(ambient_hdrplus_bezier(&curve,0.5f)-0.125f)<1e-6f);
    assert(ambient_hdrplus_bezier(&curve,1.f)==0.25f);
    curve.knee_x=0.5f;curve.knee_y=0.25f;
    assert(fabsf(ambient_hdrplus_bezier(&curve,0.25f)-0.125f)<1e-6f);
    assert(fabsf(ambient_hdrplus_bezier(&curve,0.75f)-0.53125f)<1e-6f);
    curve.anchor_count=0;curve.knee_x=curve.knee_y=0.f;
    assert(fabsf(ambient_hdrplus_bezier(&curve,0.75f)-0.75f)<1e-6f);
    curve.anchor_count=15;
    for(unsigned i=0;i<15;i++)curve.anchors[i]=(i+1)/16.f;
    assert(fabsf(ambient_hdrplus_bezier(&curve,0.625f)-0.625f)<1e-6f);
    // B3 with control points [0,1,0,1] has nonnegative derivative
    // 3*(1-2t)^2, despite descending intermediate control points.
    curve.anchor_count=2;curve.anchors[0]=1.f;curve.anchors[1]=0.f;
    assert(ambient_hdrplus_curve_monotone(&curve));
    curve.anchor_count=4;
    curve.anchors[0]=0.99f;curve.anchors[1]=0.99f;
    curve.anchors[2]=0.01f;curve.anchors[3]=0.01f;
    assert(!ambient_hdrplus_curve_monotone(&curve));
    curve.histogram_count=9;
    const uint8_t percentiles[]={1,5,10,25,50,75,90,95,99};
    for(unsigned i=0;i<9;i++)curve.histogram[i].percentage=percentiles[i];
    curve.histogram[2].percentile=0.00255f;
    curve.histogram[8].percentile=0.001f;
    assert(ambient_hdrplus_source_peak(&curve,1)==0.001f);
    assert(ambient_hdrplus_source_peak(&curve,0)==0.f); // descending v0 CFD
    curve.histogram[2].percentile=0.f;
    assert(ambient_hdrplus_source_peak(&curve,0)==0.001f);
    curve.maxscl[0]=0.1f;
    assert(ambient_hdrplus_source_peak(&curve,1)==0.1f);
    struct ambient_hdrplus m={.window_count=3,.target_nits=1000};
    for (unsigned i=0;i<3;++i) {
        m.windows[i].maxscl[0]=0.1f;
        m.windows[i].tone_mapping=true;
        m.windows[i].knee_x=0.5f;m.windows[i].knee_y=0.25f;
        m.windows[i].anchor_count=2;m.windows[i].anchors[0]=0.25f;m.windows[i].anchors[1]=0.75f;
        m.windows[i].geometry=(struct ambient_hdrplus_geometry){
            .left=0,.top=0,.right=199,.bottom=199,.center_x=100,.center_y=100,
            .semimajor_inner=20,.semimajor_outer=40,.semiminor_outer=20,
        };
    }
    struct ambient_hdrplus_mask masks[2];bool layering;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering)&&!layering);
    assert(ambient_hdrplus_weight(&masks[0],100,100)==1.f);
    assert(ambient_hdrplus_weight(&masks[0],120,100)==1.f);
    assert(fabsf(ambient_hdrplus_weight(&masks[0],130,100)-0.5f)<1e-5f);
    assert(ambient_hdrplus_weight(&masks[0],140,100)==0.f);
    assert(ambient_hdrplus_weight(&masks[0],100,130)==0.f);
    // Fig. 1 uses clockwise angles in y-down image coordinates.
    // Section 6.1 allows equal inner and outer semimajor axes.
    // The boundary pixel is then inside the internal hard selector.
    m.windows[1].geometry.semimajor_inner=40;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    assert(ambient_hdrplus_weight(&masks[0],140,100)==1.f);
    assert(ambient_hdrplus_weight(&masks[0],141,100)==0.f);
    m.windows[1].geometry.semimajor_inner=20;
    m.windows[1].geometry.angle=45;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    assert(ambient_hdrplus_weight(&masks[0],120,120)>0.5f);
    assert(ambient_hdrplus_weight(&masks[0],120,80)==0.f);
    // The ellipse center can lie outside its intersecting processing rectangle.
    m.windows[1].geometry.left=110;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    assert(ambient_hdrplus_weight(&masks[0],100,100)==0.f);
    assert(ambient_hdrplus_weight(&masks[0],120,120)>0.5f);
    m.windows[1].geometry.left=0;
    m.windows[1].geometry.angle=90;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    assert(fabsf(ambient_hdrplus_weight(&masks[0],100,130)-0.5f)<1e-5f);
    m.windows[1].geometry.overlap=1;
    assert(!ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    // Different modes are valid when the rotated selector bounds are disjoint.
    m.windows[1].geometry.center_x=40;
    m.windows[2].geometry.center_x=150;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering)&&layering);
    assert(ambient_hdrplus_weight(&masks[0],40,100)==1.f);
    assert(ambient_hdrplus_weight(&masks[1],40,100)==0.f);
    // Parallel narrow 45-degree ellipses whose AABBs overlap but
    // whose actual selected pixels are disjoint.
    struct ambient_hdrplus_geometry save1=m.windows[1].geometry,save2=m.windows[2].geometry;
    m.windows[1].geometry=(struct ambient_hdrplus_geometry){
        .left=0,.top=0,.right=199,.bottom=199,.center_x=80,.center_y=80,
        .semimajor_inner=20,.semimajor_outer=60,.semiminor_outer=5,.angle=45,.overlap=1};
    m.windows[2].geometry=m.windows[1].geometry;
    m.windows[2].geometry.center_x=100;m.windows[2].geometry.center_y=60;
    m.windows[2].geometry.overlap=0;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    assert(ambient_hdrplus_masks_disjoint(masks));
    // Independent brute-force pixel check for the accepted pair.
    for(unsigned y=0;y<200;y++)for(unsigned x=0;x<200;x++)
        assert(!(ambient_hdrplus_weight(&masks[0],x,y)>0.f&&
                 ambient_hdrplus_weight(&masks[1],x,y)>0.f));
    m.windows[2].geometry.center_x=85;m.windows[2].geometry.center_y=78;
    assert(!ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    // Large circles separated by sqrt(2000^2+1) do not intersect.
    // A broad tolerance on normalized radii used to reject this valid pair.
    m.windows[1].geometry=(struct ambient_hdrplus_geometry){
        .left=0,.top=0,.right=2200,.bottom=199,.center_x=100,.center_y=100,
        .semimajor_inner=500,.semimajor_outer=1000,.semiminor_outer=1000,.angle=0,.overlap=1};
    m.windows[2].geometry=m.windows[1].geometry;
    m.windows[2].geometry.center_x=2100;m.windows[2].geometry.center_y=101;
    m.windows[2].geometry.overlap=0;
    assert(ambient_hdrplus_spatial_supported(&m,2201,200,masks,&layering));
    // Exact tangency at an integer pixel is an overlap, even when its
    // rendered weight is zero. Different overlap modes must be rejected.
    m.windows[2].geometry.center_y=100;
    assert(!ambient_hdrplus_spatial_supported(&m,2201,200,masks,&layering));
    m.windows[1].geometry=save1;m.windows[2].geometry=save2;
    m.windows[1].geometry.center_x=m.windows[2].geometry.center_x=100;
    m.windows[2].geometry.overlap=1;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering)&&layering);
    m.targeted_grid.rows=2;
    assert(!ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    m.targeted_grid=(struct ambient_hdrplus_grid){.rows=2,.cols=2,.values={{0,3},{12,15}}};
    m.windows[0].fraction=0.75f;m.windows[0].average=0.25f;
    float factor;
    assert(ambient_hdrplus_grid_factor(&m.targeted_grid,&m.windows[0],&factor));
    assert(fabsf(factor-0.65f)<1e-6f);
    // B.3: mastering grid is an alternate denominator, not a
    // multiplier on MaxSCL. B.11: use both actual-peak factors or neither.
    m.mastering_grid=(struct ambient_hdrplus_grid){.rows=2,.cols=2,.values={{6,6},{6,6}}};
    assert(fabsf(ambient_hdrplus_normalization_nits(&m,&m.windows[0])-4000.f)<0.001f);
    float sm,tm;
    assert(ambient_hdrplus_saturation_scales(&m,&m.windows[0],4000.f,203.f,&sm,&tm));
    assert(fabsf(sm-400.f)<0.001f&&fabsf(tm-650.f)<0.001f);
    m.mastering_grid=(struct ambient_hdrplus_grid){0};
    assert(ambient_hdrplus_saturation_scales(&m,&m.windows[0],4000.f,203.f,&sm,&tm));
    assert(sm==4000.f&&tm==203.f);
    assert(fabsf(ambient_hdrplus_normalization_nits(&m,&m.windows[0])-1000.f)<0.001f);
    m.windows[0].fraction=0.f;
    assert(ambient_hdrplus_grid_factor(&m.targeted_grid,&m.windows[0],&factor)&&factor==1.f);
    m.targeted_grid=(struct ambient_hdrplus_grid){0};m.windows[0].saturation_mapping=true;
    m.windows[0].saturation_weight=63;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    m.windows[0].saturation_mapping=false;m.windows[2].geometry.right=200;
    assert(!ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    m.window_count=2;
    assert(ambient_hdrplus_spatial_supported(&m,200,200,masks,&layering));
    assert(ambient_hdrplus_weight(&masks[1],100,100)==0.f);
}

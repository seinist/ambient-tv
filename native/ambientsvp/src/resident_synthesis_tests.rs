//! Actual GPU coverage and synthesis-equation comparisons against the
//! pinned Open-SVPFlow mask implementation.
use super::*;
use wgpu::util::DeviceExt;
use svpflow_core::smooth::{FieldShape,VectorField};

fn device()->(wgpu::Device,wgpu::Queue){
    let instance=wgpu::Instance::new(&wgpu::InstanceDescriptor{
        backends:wgpu::Backends::VULKAN,..Default::default()
    });
    let adapter=pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions::default()))
        .expect("Vulkan adapter required");
    pollster::block_on(adapter.request_device(&wgpu::DeviceDescriptor{
        label:Some("SVP native masks reference"),required_features:wgpu::Features::empty(),
        required_limits:wgpu::Limits::default().using_resolution(adapter.limits()),
        memory_hints:wgpu::MemoryHints::MemoryUsage,
    },None)).unwrap()
}
fn bytes(words:&[i32])->Vec<u8>{words.iter().flat_map(|x|x.to_le_bytes()).collect()}
fn words(data:&[u8])->Vec<i32>{data.chunks_exact(4).map(|p|i32::from_le_bytes(p.try_into().unwrap())).collect()}
fn read(device:&wgpu::Device,queue:&wgpu::Queue,mut encoder:wgpu::CommandEncoder,
    source:&wgpu::Buffer,size:u64)->Vec<i32>{
    let out=device.create_buffer(&wgpu::BufferDescriptor{label:None,size,
        usage:wgpu::BufferUsages::MAP_READ|wgpu::BufferUsages::COPY_DST,mapped_at_creation:false});
    encoder.copy_buffer_to_buffer(source,0,&out,0,size);
    queue.submit([encoder.finish()]);
    let slice=out.slice(..);
    let (tx,rx)=std::sync::mpsc::channel();
    slice.map_async(wgpu::MapMode::Read,move |r|{let _=tx.send(r);});
    // wgpu 24 abandons Maintain::Wait after 60 s and then treats the submission
    // as complete. A software driver still compiling a large shader would have
    // its buffers, bind group and pipeline destroyed underneath it (SIGSEGV in
    // the JIT code) and the mapped buffer would read as unwritten zeroes.
    // Observe the real fence instead, as the production paths do.
    let deadline=std::time::Instant::now()+std::time::Duration::from_secs(900);
    loop{
        let _=device.poll(wgpu::Maintain::Poll);
        match rx.try_recv(){
            Ok(result)=>{result.unwrap();break;}
            Err(std::sync::mpsc::TryRecvError::Disconnected)=>panic!("readback map disconnected"),
            Err(_) if std::time::Instant::now()>=deadline=>panic!("GPU readback did not complete within 900 s"),
            Err(_)=>std::thread::sleep(std::time::Duration::from_millis(2)),
        }
    }
    let data=slice.get_mapped_range();let result=words(&data);
    drop(data);out.unmap();result
}
fn pipeline(device:&wgpu::Device,module:&wgpu::ShaderModule,layout:Option<&wgpu::PipelineLayout>,entry:&str)->wgpu::ComputePipeline{
    device.create_compute_pipeline(&wgpu::ComputePipelineDescriptor{
        label:None,layout,module,entry_point:Some(entry),compilation_options:Default::default(),cache:None
    })
}
#[test]
#[ignore="requires Vulkan, including Mesa software Vulkan"]
fn coverage_and_sad_masks_match_upstream(){
    let (device,queue)=device();
    let layout=device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor{
        label:None,entries:&[
            wgpu::BindGroupLayoutEntry{binding:6,visibility:wgpu::ShaderStages::COMPUTE,
                ty:wgpu::BindingType::Buffer{ty:wgpu::BufferBindingType::Storage{read_only:false},
                    has_dynamic_offset:false,min_binding_size:None},count:None},
            wgpu::BindGroupLayoutEntry{binding:7,visibility:wgpu::ShaderStages::COMPUTE,
                ty:wgpu::BindingType::Buffer{ty:wgpu::BufferBindingType::Uniform,
                    has_dynamic_offset:false,min_binding_size:None},count:None},
        ]});
    let pipeline_layout=device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor{
        label:None,bind_group_layouts:&[&layout],push_constant_ranges:&[]});
    let (gw,gh)=(7,5);let n=(gw*gh) as usize;
    for (block,overlap) in [(8,0),(16,4),(32,16)]{
        for pel in [1,2,4]{
            let step=block-overlap;
            let shape=FieldShape{flags:3,block_w:block,block_h:block,pel,
                width:gw*step+overlap,height:gh*step+overlap,overlap_x:overlap,
                overlap_y:overlap,grid_w:gw,grid_h:gh,selector:0};
            let mut field=VectorField::new(shape);
            let mut data=vec![0i32;(10*n+3)*4];
            // Exact upstream packet framing: B->A first, A->B second.
            let mut payload=vec![0i32;18+4*n];
            payload[0]=16;payload[1]=160;payload[2]=3;
            payload[16]=(2*n+1) as i32;payload[17+2*n]=(2*n+1) as i32;
            for dir in 0..2{
                for i in 0..n{
                    let j=dir*n+i;
                    let x=if i%5==0{0}else{(i as i32*17%53-26)*pel+(i as i32%pel)};
                    let y=if i%7==0{0}else{(i as i32*13%35-17)*pel-(i as i32%pel)};
                    let sign=if dir==0{1}else{-1};
                    let sad=((i*173+dir*291)%(block*block*80) as usize) as i32;
                    data[4*j..4*j+4].copy_from_slice(&[x*sign,y*sign,0,pel]);
                    data[4*(4*n+3+j)]=sad;
                    let base=if dir==1{17}else{18+2*n};
                    payload[base+2*i]=((x*sign)<<16)|((y*sign)&65535);
                    payload[base+2*i+1]=sad;
                }
            }
            assert!(field.update(&bytes(&payload)));
            for artifacts in [1,2,3]{
                let t=ResidentTuning{block:block as u32,overlap:overlap as u32,pel:pel as u32,
                    radius:1,satd:0,chroma:1,lambda:64,pnew:50,scene:50,artifacts};
                let module=device.create_shader_module(wgpu::ShaderModuleDescriptor{
                    label:None,source:wgpu::ShaderSource::Wgsl(mask_source(0,t).into())});
                let pipelines=["clear","scatter","finish"].map(|entry|pipeline(&device,&module,Some(&pipeline_layout),entry));
                let source=device.create_buffer_init(&wgpu::util::BufferInitDescriptor{
                    label:None,contents:&bytes(&data),usage:wgpu::BufferUsages::STORAGE|wgpu::BufferUsages::COPY_SRC});
                for phase in [0,31,64,127,128,201,256]{
                    // Full coverage first, then SAD-only on the same
                    // buffer: the latter must overwrite stale coverage.
                    for coverage in [1,0]{
                    let uniform=device.create_buffer_init(&wgpu::util::BufferInitDescriptor{
                        label:None,contents:&bytes(&[gw,gh,phase,coverage]),usage:wgpu::BufferUsages::UNIFORM});
                    let bind=device.create_bind_group(&wgpu::BindGroupDescriptor{label:None,layout:&layout,entries:&[
                        wgpu::BindGroupEntry{binding:6,resource:source.as_entire_binding()},
                        wgpu::BindGroupEntry{binding:7,resource:uniform.as_entire_binding()},
                    ]});
                    let mut encoder=device.create_command_encoder(&Default::default());
                    let first=if coverage!=0{0}else{2};
                    let groups=[n.div_ceil(64),(2*n).div_ceil(64),n.div_ceil(64)];
                    for (p,&groups) in pipelines[first..].iter().zip(&groups[first..]){
                        let mut pass=encoder.begin_compute_pass(&Default::default());
                        pass.set_pipeline(p);pass.set_bind_group(0,&bind,&[]);pass.dispatch_workgroups(groups as u32,1,1);
                    }
                    let actual=read(&device,&queue,encoder,&source,(data.len()*4) as u64);
                    let mut expected=[vec![0u8;n],vec![0u8;n],vec![0u8;n],vec![0u8;n]];
                    if coverage!=0{
                        field.cover_mask(&mut Vec::new(),true,&mut expected[1],100,phase,gw,gh);
                        field.cover_mask(&mut Vec::new(),false,&mut expected[2],100,256-phase,gw,gh);
                    }
                    if artifacts>1{
                        let scale=if artifacts==2{0.005}else{0.01};
                        field.sad_mask(false,&mut expected[0],scale,1.0,gw,gh);
                        field.sad_mask(true,&mut expected[3],scale,1.0,gw,gh);
                    }
                    for j in 0..n{
                        for c in 0..4{
                            assert_eq!(actual[4*(7*n+3+j)+c],i32::from(expected[c][j]),
                                "block={block} overlap={overlap} pel={pel} artifacts={artifacts} phase={phase} coverage={coverage} cell={j} channel={c}");
                        }
                    }
                    }
                }
            }
        }
    }
}

// Compare the actual packed workgroup cache and its motion differences
// with the original uncached sampler, including clipped edge blocks.
#[test]
#[ignore="requires Vulkan, including Mesa software Vulkan"]
fn quality_source_cache_matches_direct_samples_and_differences(){
    let (device,queue)=device();
    let (width,height)=(38u32,34u32);
    let extent=wgpu::Extent3d{width,height,depth_or_array_layers:1};
    // The transport flags are a uniform: planar, NV and RGB runs of one tuning
    // share one compiled probe instead of rebuilding an identical shader.
    for mode in [0,3]{
        // Mode 3 binds RGBA16F in production, not normalized 8-bit RGB.
        // Exercise real half-float sampling, including finite values outside
        // [0,1] which the scalar/vector code must clamp identically.
        let (format,bpp)=if mode==3{
            (wgpu::TextureFormat::Rgba16Float,8)
        }else{
            (wgpu::TextureFormat::Rgba8Unorm,4)
        };
        let textures:[wgpu::Texture;2]=std::array::from_fn(|direction|{
            let texture=device.create_texture(&wgpu::TextureDescriptor{
                label:Some("quality source cache fixture"),size:extent,
                mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,
                format,view_formats:&[],
                usage:wgpu::TextureUsages::TEXTURE_BINDING|wgpu::TextureUsages::COPY_DST,
            });
            let pixels:Vec<u8>=if mode==3{
                (0..width*height*4).flat_map(|i|{
                    let n=i*73+i/13*17+direction as u32*113;
                    let code:u16=match n%16{
                        0=>0xbc00,1=>0x8001,2=>0x8000,3=>0,4=>1,
                        5=>0x03ff,6=>0x0400,7=>0x3bff,8=>0x3c00,
                        9=>0x3c01,10=>0x4000,_=>(n%0x3c01) as u16,
                    };
                    code.to_le_bytes()
                }).collect()
            }else{
                (0..width*height*4).map(|i|
                    ((i*73+i/13*17+direction as u32*113)%256) as u8).collect()
            };
            assert_eq!(pixels.len(),(width*height*bpp) as usize);
            queue.write_texture(wgpu::TexelCopyTextureInfo{texture:&texture,mip_level:0,
                origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},
                &pixels,wgpu::TexelCopyBufferLayout{offset:0,bytes_per_row:Some(width*bpp),
                    rows_per_image:Some(height)},extent);
            texture
        });
        let views=textures.each_ref().map(|t|t.create_view(&Default::default()));
        // Preserve the planar matrix; RGB exercises every distinct sub-pel FIR.
        // PEL=1 never evaluates FILTER, so one full-pel case is sufficient.
        for &(block,pel,filter) in &[(8,1,0),(16,2,0),(16,2,1),(16,2,2),(32,4,0),(32,4,1),(32,4,2)]{
            let planar=mode==0&&matches!((block,pel,filter),(8,1,0)|(16,2,1)|(32,4,2));
            let transports:&[i32]=if planar{&[0,0x30000,0x40000]}else{&[0x40000]};
            for chroma in [0,1]{
                let t=ResidentTuning{block,overlap:0,pel,radius:4,satd:1,chroma,
                    lambda:64,pnew:50,scene:50,artifacts:2};
                let mut weights=ResidentSearchWeights::legacy(t);weights.filter=filter;
                // Each case compiles a fully inlined probe; name it before a driver can fail.
                eprintln!("cache probe mode={mode} block={block} pel={pel} filter={filter} chroma={chroma} transports={transports:x?}");
                let mut source=quality_source(mode,t,weights).unwrap();
                source.push_str(r#"
fn rgb_reference(t:texture_2d<f32>,p:vec2i,hi:vec2i,plane:u32)->i32{
    let r=sample_plane(t,p,hi,0u);
    let g=sample_plane(t,p,hi,1u);
    let b=sample_plane(t,p,hi,2u);
    let y=(54*r+183*g+19*b+128)/256;
    // Signed color differences, not independent RGB luminance weights.
    if plane==1u{return (b-y)/2;}
    if plane==2u{return (r-y)/2;}
    return y;
}
fn code_reference(p:vec2i,plane:u32,second:bool)->i32{
    if (geometry.w&0x40000u)==0u{return code(p,plane,second);}
    let hi=vec2i(geometry.xy)-vec2i(1);
    let full_p=p*select(1,2,plane!=0u);
    if second{return rgb_reference(by,full_p,hi,plane);}
    return rgb_reference(ay,full_p,hi,plane);
}
@compute @workgroup_size(64)
fn cache_probe(@builtin(workgroup_id) g:vec3u,@builtin(local_invocation_index) lane:u32){
    let origin=vec2i(vec2u(select(0u,geometry.x-2u,g.x!=0u),
        select(0u,geometry.y-2u,g.y!=0u)));
    let reverse=g.z!=0u;
    cache_source(origin,reverse,lane);
    let samples=BLOCK*BLOCK+select(0,2*(BLOCK/2)*(BLOCK/2),CHROMA);
    let group=g.x+2u*g.y+4u*g.z;
    for(var i=lane;i<u32(samples);i+=64u){
        var plane=0u;
        var index=i32(i);
        var side=BLOCK;
        var start=origin;
        let luma=BLOCK*BLOCK;
        if index>=luma{
            let area=(BLOCK/2)*(BLOCK/2);
            index-=luma;
            plane=1u+u32(index/area);
            index%=area;
            side=BLOCK/2;
            start=origin/2;
        }
        let offset=vec2i(index%side,index/side);
        let point=start+offset;
        let size=vec2i(geometry.xy)/select(1,2,plane!=0u);
        var reference=0;
        var delta=0;
        let mv=vec2i(i32(i%9u)-4,i32((i/9u)%9u)-4);
        if all(point<size){
            let v=select(mv,mv>>vec2u(1u),plane!=0u);
            // One inlined reference sampler serves both directions; a second
            // copy only multiplies the code a software driver must compile.
            var moved=0;
            for(var k=0u;k<2u;k++){
                let value=code_reference(point*PEL+select(vec2i(0),v,k==1u),plane,reverse!=(k==1u));
                if k==0u{reference=value;}else{moved=value;}
            }
            delta=reference-moved;
        }
        fields[group*u32(samples)+i]=vec4i(cached_source(offset,plane),reference,
            diff(start,offset,mv,plane,reverse),delta);
    }
}
"#);
                let module=device.create_shader_module(wgpu::ShaderModuleDescriptor{
                    label:None,source:wgpu::ShaderSource::Wgsl(source.into())});
                let p=pipeline(&device,&module,None,"cache_probe");
                for &flags in transports{
                let samples=block*block+if chroma!=0{2*(block/2)*(block/2)}else{0};
                let size=u64::from(samples)*8*16;
                let output=device.create_buffer(&wgpu::BufferDescriptor{label:None,size,
                    usage:wgpu::BufferUsages::STORAGE|wgpu::BufferUsages::COPY_SRC,mapped_at_creation:false});
                let uniform=device.create_buffer_init(&wgpu::util::BufferInitDescriptor{
                    label:None,contents:&bytes(&[width as i32,height as i32,0,flags]),
                    usage:wgpu::BufferUsages::UNIFORM});
                let bind=device.create_bind_group(&wgpu::BindGroupDescriptor{label:None,
                    layout:&p.get_bind_group_layout(0),entries:&[
                        wgpu::BindGroupEntry{binding:0,resource:wgpu::BindingResource::TextureView(&views[0])},
                        wgpu::BindGroupEntry{binding:1,resource:wgpu::BindingResource::TextureView(&views[0])},
                        wgpu::BindGroupEntry{binding:2,resource:wgpu::BindingResource::TextureView(&views[0])},
                        wgpu::BindGroupEntry{binding:3,resource:wgpu::BindingResource::TextureView(&views[1])},
                        wgpu::BindGroupEntry{binding:4,resource:wgpu::BindingResource::TextureView(&views[1])},
                        wgpu::BindGroupEntry{binding:5,resource:wgpu::BindingResource::TextureView(&views[1])},
                        wgpu::BindGroupEntry{binding:6,resource:output.as_entire_binding()},
                        wgpu::BindGroupEntry{binding:7,resource:uniform.as_entire_binding()},
                    ]});
                let mut encoder=device.create_command_encoder(&Default::default());
                {
                    let mut pass=encoder.begin_compute_pass(&Default::default());
                    pass.set_pipeline(&p);pass.set_bind_group(0,&bind,&[]);
                    pass.dispatch_workgroups(2,2,2);
                }
                let actual=read(&device,&queue,encoder,&output,size);
                assert_eq!(actual.len(),(samples*8*4) as usize);
                // Equal pairs alone would also accept a probe that never ran.
                assert!(actual.chunks_exact(4).any(|pair|pair[0]!=0||pair[1]!=0),
                    "probe wrote no samples: mode={mode} flags={flags} block={block} pel={pel} chroma={chroma}");
                for (i,pair) in actual.chunks_exact(4).enumerate(){
                    assert_eq!(pair[0],pair[1],"cache mode={mode} flags={flags} block={block} pel={pel} chroma={chroma} sample={i}");
                    assert_eq!(pair[2],pair[3],"difference mode={mode} flags={flags} block={block} pel={pel} chroma={chroma} sample={i}");
                }
                }
            }
        }
    }
}

#[test]
#[ignore="requires Vulkan, including Mesa software Vulkan"]
fn all_synthesis_equations_match_reference(){
    let (device,queue)=device();
    let t=ResidentTuning{block:16,overlap:4,pel:4,radius:1,satd:0,chroma:1,lambda:64,pnew:50,scene:50,artifacts:3};
    // Use the exact production family code, but probe just its equations
    // with independent fixed samples to isolate algorithm choice from search.
    let mut source=tuned_synthesis(SYNTHESIS,t,0).unwrap();
    source.push_str(r#"
@group(1) @binding(0) var<storage,read_write> results:array<vec4f>;
@compute @workgroup_size(1)
fn probe(@builtin(global_invocation_id) id:vec3u){
    var algorithms=array<u32,7>(1u,2u,11u,13u,21u,22u,23u);
    let algo=algorithms[id.x];
    let time=f32(id.y)/256.0;
    let mask=vec4f(0.13,0.77,0.21,0.44);
    let m=FamilyMotion(vec2f(0),vec2f(0),vec2f(0),vec2f(0),mask,time,false,true);
    results[id.y*7u+id.x]=family_blend(vec4f(0.15),vec4f(0.83),vec4f(0.62),vec4f(0.29),
        vec4f(0.49),vec4f(0.35),m,algo);
}
"#);
    let module=device.create_shader_module(wgpu::ShaderModuleDescriptor{
        label:None,source:wgpu::ShaderSource::Wgsl(source.into())});
    let p=pipeline(&device,&module,None,"probe");
    let size=7*257*16;
    let output=device.create_buffer(&wgpu::BufferDescriptor{label:None,size,
        usage:wgpu::BufferUsages::STORAGE|wgpu::BufferUsages::COPY_SRC,mapped_at_creation:false});
    let empty=device.create_bind_group(&wgpu::BindGroupDescriptor{label:None,layout:&p.get_bind_group_layout(0),entries:&[]});
    let bind=device.create_bind_group(&wgpu::BindGroupDescriptor{label:None,layout:&p.get_bind_group_layout(1),entries:&[
        wgpu::BindGroupEntry{binding:0,resource:output.as_entire_binding()}]});
    let mut encoder=device.create_command_encoder(&Default::default());
    {
        let mut pass=encoder.begin_compute_pass(&Default::default());
        pass.set_pipeline(&p);pass.set_bind_group(0,&empty,&[]);pass.set_bind_group(1,&bind,&[]);
        pass.dispatch_workgroups(7,257,1);
    }
    let got=read(&device,&queue,encoder,&output,size);
    let lerp=|a:f32,b:f32,t:f32|a+(b-a)*t;
    let med=|a:f32,b:f32,c:f32|a.min(b).max(a.max(b).min(c));
    let (f,b,f0,b0,ff,bb)=(0.15,0.83,0.62,0.29,0.49,0.35);
    let (x,y,z,w)=(0.13,0.77,0.21,0.44);
    for phase in 0..=256{
        let t=phase as f32/256.0;
        let sad_blend=if phase>126{1.0-0.7*(1.0-t)}else{t*0.7};
        for (i,algo) in [1,2,11,13,21,22,23].into_iter().enumerate(){
            let q=match algo{
                1=>lerp(b,b0,x),
                2 if phase>127=>lerp(b,b0,x),
                2=>lerp(f,f0,w),
                _=>{
                    let value=match algo{
                        11=>lerp(f,b,t),
                        13=>med(f,b,lerp(f0,b0,sad_blend)),
                        21=>lerp(lerp(f,b,y),lerp(b,f,z),t),
                        22=>med(lerp(f,b,y),lerp(b,f,z),lerp(f0,b0,t)),
                        23=>lerp(lerp(f,med(b,bb,f),y),lerp(b,med(b,ff,f),z),t),
                        _=>unreachable!()
                    };
                    lerp(value,lerp(f0,b0,sad_blend),f32::max(x,w))
                }
            };
            for c in 0..4{
                let actual=f32::from_bits(got[(phase*7+i)*4+c] as u32);
                assert!((actual-q).abs()<2e-6,"algorithm {algo} phase {phase}: {actual} != {q}");
            }
        }
    }
}

/// Share of interior blocks whose forward and reverse vectors equal the true
/// displacement, for the resident MOTION shader `source` and its causal schedule.
fn motion_accuracy(source:&str,shift:(i32,i32))->f64{motion_accuracy_step(source,shift,16)}
fn motion_accuracy_step(source:&str,shift:(i32,i32),step:u32)->f64{
    const W:u32=256;const H:u32=128;
    let (gw,gh)=(W/step,H/step);
    let (device,queue)=device();
    let noise=|x:i32,y:i32|->u8{
        let h=|a:i32,b:i32|((a.wrapping_mul(73856093)^b.wrapping_mul(19349663)) as u32).wrapping_mul(2654435761)>>24;
        ((h(x/3,y/3)+h(x/7+101,y/7+57)+h(x/13+7,y/13+3))/3) as u8
    };
    let texture=|dx:i32,dy:i32|{
        let mut data=Vec::with_capacity((W*H*4) as usize);
        for y in 0..H as i32{for x in 0..W as i32{let v=noise(x-dx,y-dy);data.extend_from_slice(&[v,v,v,255]);}}
        device.create_texture_with_data(&queue,&wgpu::TextureDescriptor{label:None,
            size:wgpu::Extent3d{width:W,height:H,depth_or_array_layers:1},mip_level_count:1,sample_count:1,
            dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,
            usage:wgpu::TextureUsages::TEXTURE_BINDING,view_formats:&[]},wgpu::util::TextureDataOrder::LayerMajor,&data)
            .create_view(&Default::default())
    };
    let (a,b)=(texture(0,0),texture(shift.0,shift.1));
    let size=u64::from(gw*gh*2*16);
    let fields=device.create_buffer_init(&wgpu::util::BufferInitDescriptor{label:None,
        contents:&vec![0u8;size as usize],usage:wgpu::BufferUsages::STORAGE|wgpu::BufferUsages::COPY_SRC});
    let module=device.create_shader_module(wgpu::ShaderModuleDescriptor{label:None,source:wgpu::ShaderSource::Wgsl(source.into())});
    let compute=pipeline(&device,&module,None,"analyse");
    let layout=compute.get_bind_group_layout(0);
    let mut passes:Vec<(u32,u32,u32)>=vec![(0,gw,gh*2),(1<<30,gw,gh*2),((1<<30)|(1<<29),gw,gh*2)];
    for wave in 0..gw+2*(gh-1){
        let groups=super::causal_wave_groups(gw,gh,wave);
        if groups>0{passes.push(((1<<28)|(wave<<16),groups,2));}
    }
    let mut encoder=device.create_command_encoder(&Default::default());
    for &(mode,x,y) in &passes{
        let uniform=device.create_buffer_init(&wgpu::util::BufferInitDescriptor{label:None,
            contents:&bytes(&[W as i32,H as i32,gw as i32,(gh|mode) as i32]),usage:wgpu::BufferUsages::UNIFORM});
        let group=device.create_bind_group(&wgpu::BindGroupDescriptor{label:None,layout:&layout,entries:&[
            wgpu::BindGroupEntry{binding:0,resource:wgpu::BindingResource::TextureView(&a)},
            wgpu::BindGroupEntry{binding:1,resource:wgpu::BindingResource::TextureView(&b)},
            wgpu::BindGroupEntry{binding:2,resource:fields.as_entire_binding()},
            wgpu::BindGroupEntry{binding:3,resource:uniform.as_entire_binding()}]});
        let mut pass=encoder.begin_compute_pass(&Default::default());
        pass.set_pipeline(&compute);pass.set_bind_group(0,&group,&[]);pass.dispatch_workgroups(x,y,1);
    }
    let field=read(&device,&queue,encoder,&fields,size);
    let count=(gw*gh) as usize;let (mut good,mut total)=(0,0);
    for y in 1..gh-1{for x in 1..gw-1{
        let i=(y*gw+x) as usize;total+=2;
        if (field[i*4],field[i*4+1])==shift{good+=1;}
        if (field[(count+i)*4],field[(count+i)*4+1])==(-shift.0,-shift.1){good+=1;}
    }}
    f64::from(good)/f64::from(total)
}

#[test]
#[ignore="requires Vulkan, including Mesa software Vulkan"]
fn sparse_motion_sampling_keeps_vector_accuracy(){
    let sparse=crate::resident::MOTION.replace("y<16;y+=2","y<16;y+=4").replace("x<16;x+=2","x<16;x+=4");
    for shift in [(5,-3),(11,-7),(23,14)]{
        let dense=motion_accuracy(crate::resident::MOTION,shift);
        let thin=motion_accuracy(&sparse,shift);
        eprintln!("shift {shift:?}: dense {:.1} %, sparse {:.1} %",dense*100.0,thin*100.0);
        // Small motion must stay exact; large motion may lose some exact vectors (82.7 → 60.7 %
        // at 23,14 on this 3-pixel texture), the price of 2.5× faster search on Mali-G57.
        if shift.0.abs()<16{assert!(thin+0.05>=dense,"sparse sampling lost accuracy at {shift:?}: {thin} < {dense}");}
        else{assert!(thin>=0.5,"sparse sampling lost too much at {shift:?}: {thin}");}
    }
}

#[test]
#[ignore="requires Vulkan, including Mesa software Vulkan"]
fn arm_tuned_sparse_grid_finds_vectors(){
    let o=super::ResidentOptions{preset:1,..Default::default()};
    let (t,_,_)=o.resolve(960,540).unwrap();
    let source=super::tuned_motion_source(0,t,2).unwrap();
    let dense=super::tuned_motion_source(0,t,1).unwrap();
    for shift in [(5,-3),(11,-7),(23,14)]{
        let thin=motion_accuracy_step(&source,shift,t.step());
        let full=motion_accuracy_step(&dense,shift,t.step());
        eprintln!("block {} shift {shift:?}: tuned {:.1} %, tuned sparse {:.1} %",t.block,full*100.0,thin*100.0);
        assert!(thin>=0.5,"tuned sparse grid lost too much at {shift:?}: {thin}");
    }
}

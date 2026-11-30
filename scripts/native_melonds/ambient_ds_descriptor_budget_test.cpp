// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_descriptor_budget.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds::vk;
int main(){
    unsigned count=0;
    for(unsigned sets=0;sets<8;++sets)for(unsigned uniforms=0;uniforms<8;++uniforms)
      for(unsigned images=0;images<8;++images){
        DescriptorBudget budget;budget.initialize({sets,uniforms,images});
        for(unsigned s=0;s<9;++s)for(unsigned u=0;u<9;++u)for(unsigned i=0;i<9;++i){
            budget.recycle();
            const bool fits=s<=sets&&u<=uniforms&&i<=images;
            assert(budget.fits({s,u,i})==fits&&budget.record({s,u,i})==fits);
            const auto used=budget.used();
            assert(used.sets==(fits?s:0)&&used.uniforms==(fits?u:0)&&used.images==(fits?i:0));
            const bool pressure=fits&&((s&&2*s>=sets)||(u&&2*u>=uniforms)||(i&&2*i>=images));
            assert(budget.pressured()==pressure);
            assert(!budget.record({UINT64_MAX,0,0}));
            assert(budget.used().sets==used.sets);
            ++count;
        }
      }
    // Sequential reservations share a pool: a rejection in one dimension
    // must not consume capacity in either of the other two dimensions.
    unsigned sequential=0;
    for(unsigned sets=0;sets<4;++sets)for(unsigned uniforms=0;uniforms<4;++uniforms)
      for(unsigned images=0;images<4;++images)
        for(unsigned a=0;a<=sets;++a)for(unsigned b=0;b<=uniforms;++b)
          for(unsigned c=0;c<=images;++c)
            for(unsigned s=0;s<5;++s)for(unsigned u=0;u<5;++u)for(unsigned i=0;i<5;++i){
                DescriptorBudget budget;budget.initialize({sets,uniforms,images});
                assert(budget.record({a,b,c}));
                const bool fits=s<=sets-a&&u<=uniforms-b&&i<=images-c;
                assert(budget.fits({s,u,i})==fits&&budget.record({s,u,i})==fits);
                const auto used=budget.used();
                assert(used.sets==a+(fits?s:0)&&used.uniforms==b+(fits?u:0)&&used.images==c+(fits?i:0));
                assert(budget.record({sets-used.sets,uniforms-used.uniforms,images-used.images}));
                assert(!budget.record({1,0,0})&&!budget.record({0,1,0})&&!budget.record({0,0,1}));
                assert(budget.used().sets==sets&&budget.used().uniforms==uniforms&&budget.used().images==images);
                budget.recycle();assert(!budget.pressured()&&budget.fits({sets,uniforms,images}));
                ++sequential;
            }
    DescriptorBudget extreme;extreme.initialize({UINT64_MAX,UINT64_MAX,UINT64_MAX});
    const uint64_t below=UINT64_MAX/2;
    assert(extreme.record({below,below,below})&&!extreme.pressured());
    assert(extreme.record({1,0,0})&&extreme.pressured());
    assert(!extreme.record({UINT64_MAX,1,1}));
    assert(extreme.used().sets==below+1&&extreme.used().uniforms==below&&extreme.used().images==below);
    assert(extreme.record({below,below+1,below+1}));
    assert(extreme.used().sets==UINT64_MAX&&extreme.used().uniforms==UINT64_MAX&&extreme.used().images==UINT64_MAX);
    assert(!extreme.record({0,0,1}));
    extreme.initialize({1,2,3});assert(extreme.fits({1,2,3})&&!extreme.pressured());
    std::printf("PASS %u sequential descriptor reservations plus uint64 limits\n",sequential);
    DescriptorBudget scene;scene.initialize({4096,8192,16384});
    const DescriptorCounts reserve{2052,2052,6156};
    assert(scene.record({2047,4000,8000})&&!scene.pressured()&&!scene.fits(reserve));
    scene.recycle();assert(scene.fits(reserve)&&!scene.pressured());
    assert(scene.record(reserve)&&scene.pressured());
    std::printf("PASS %u independent descriptor budget configurations plus 3D reserve\n",count);
}

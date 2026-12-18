// navplan (built from MaaEnd's AGPL-3.0 navmesh planner, agent/cpp-algo/source/Navmesh):
// stdin lines "zone sx sy gx gy floor_y goal_deck_y n cx1 cy1 r1 ... cxn cyn rn" (heights -1e30 = none)
// or "warm zone" -> one JSON line per request.
#include "BaseNavReader.h"
#include "RecastNavRoute.h"
#include <chrono>
#include <cstdio>
#include <iostream>
#include <sstream>
using namespace navmesh;
static float opt(double v){ return std::isnan(v)? kBaseNavFloorYNone : (float)v; }
int main(int argc,char**argv){
  if(argc<2){fprintf(stderr,"usage: navplan base.nav.gz [nogo.json]\n");return 2;}
  auto t0=std::chrono::steady_clock::now();
  auto r=LoadBaseNavPack(argv[1]);
  if(!LoadSucceeded(r)){printf("{\"ok\":false,\"error\":\"load %s\"}\n",ToString(r.status));return 1;}
  auto&pack=*r.pack;
  auto planner=BuildBaseNavPlanner(pack,std::move(pack.links));
  recast::RecastNavEngine engine;
  recast::LoadRecastNavEngine(&engine,pack,argc>2?argv[2]:"/nonexistent/nogo.json");
  auto ms=[&]{return std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-t0).count();};
  printf("{\"ready\":true,\"load_ms\":%.0f}\n",ms()); fflush(stdout);
  std::string line;
  const std::vector<uint32_t> none;
  while(std::getline(std::cin,line)){
    std::istringstream in(line); std::string zn; double sx,sy,gx,gy,fy=NAN,gd=NAN;
    if(line.rfind("warm ",0)==0){ t0=std::chrono::steady_clock::now(); auto z=FindBaseNavZoneByName(pack,line.substr(5));
      if(z){recast::WarmRecastZone(&engine,pack,planner,z->name);} printf("{\"ok\":%s,\"ms\":%.0f}\n",z?"true":"false",ms()); fflush(stdout); continue; }
    if(!(in>>zn>>sx>>sy>>gx>>gy)){printf("{\"ok\":false,\"error\":\"bad request\"}\n");fflush(stdout);continue;}
    if(in>>fy){ if(fy<-1e29) fy=NAN; } if(in>>gd){ if(gd<-1e29) gd=NAN; }
    std::vector<BaseNavNoGoDisc> discs; int nd=0; if(in>>nd) for(int i=0;i<nd&&i<64;i++){ double cx,cy,cr; if(!(in>>cx>>cy>>cr))break; discs.push_back({{cx,cy},cr}); }
    t0=std::chrono::steady_clock::now();
    // tier names project to their geometry zone
    auto proj_s=ProjectToBase(pack,zn,sx,sy), proj_g=ProjectToBase(pack,zn,gx,gy);
    if(!proj_s||!proj_g){printf("{\"ok\":false,\"error\":\"unknown zone\"}\n");fflush(stdout);continue;}
    float zfloor=FloorYForZoneName(pack,zn);
    recast::RecastPlanRequest req{.zone_name=proj_s->geometry_zone->name,.start={proj_s->x,proj_s->y},.goal={proj_g->x,proj_g->y},
      .start_floor_y=std::isnan(fy)?zfloor:(float)fy,.goal_floor_y=std::isnan(fy)?zfloor:(float)fy,.goal_deck_y=opt(gd),.no_go_discs=discs};
    auto p=recast::PlanRecastRoute(&engine,pack,planner,req,nullptr,nullptr,nullptr,nullptr,nullptr);
    if(!p.ok){printf("{\"ok\":false,\"error\":\"%s\",\"no_go\":%s,\"ms\":%.0f}\n",ToString(p.failure),p.no_go?"true":"false",ms());fflush(stdout);continue;}
    std::ostringstream o; o.precision(6);
    o<<"{\"ok\":true,\"zone\":\""<<req.zone_name<<"\",\"ms\":"<<(int)ms()<<",\"length\":"<<p.length<<",\"points\":[";
    for(size_t i=0;i<p.points.size();i++){o<<(i?",":"")<<"["<<p.points[i].x<<","<<p.points[i].y;
      if(i<p.heights.size())o<<","<<p.heights[i]; o<<"]";}
    o<<"],\"clearance\":[";for(size_t i=0;i<p.clearance.size();i++)o<<(i?",":"")<<p.clearance[i];
    o<<"],\"waypoints\":[";for(size_t i=0;i<p.waypoints.size();i++)o<<(i?",":"")<<p.waypoints[i];
    o<<"],\"drops\":[";for(size_t i=0;i<p.drops.size();i++)o<<(i?",":"")<<"["<<p.drops[i].index<<","<<p.drops[i].height<<"]";
    o<<"],\"ropes\":[";for(size_t i=0;i<p.ropes.size();i++)o<<(i?",":"")<<"["<<p.ropes[i].index<<","<<p.ropes[i].uid<<"]";
    o<<"],\"jump_pads\":[";for(size_t i=0;i<p.jump_pads.size();i++)o<<(i?",":"")<<"["<<p.jump_pads[i].index<<","<<p.jump_pads[i].pad_uid<<"]";
    o<<"],\"lifters\":"<<p.lifters.size()<<",\"boats\":"<<p.boats.size()<<",\"warnings\":"<<p.warnings.size()<<"}";
    printf("%s\n",o.str().c_str()); fflush(stdout);
  }
}

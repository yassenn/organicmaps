layout (location = 0) in vec3 a_position;
layout (location = 1) in vec3 a_normal;
layout (location = 2) in vec2 a_colorTexCoord;

#ifdef ENABLE_VTF
layout (location = 0) out LOW_P vec4 v_color;
#else
layout (location = 1) out vec2 v_colorTexCoord;
#endif

// How bright, and how opaque.
layout (location = 2) out vec2 v_shade;

layout (binding = 0) uniform UBO
{
  mat4 u_modelView;
  mat4 u_projection;
  mat4 u_pivotTransform;
  vec2 u_contrastGamma;
  float u_opacity;
  float u_zScale;
  float u_interpolation;
  float u_isOutlinePass;
  float u_lineWidthScale;
  vec4 u_terrainRow0;
  vec4 u_terrainRow1;
};

layout (binding = 4) uniform HIGH_P sampler2D u_terrainTex;

#ifdef ENABLE_VTF
layout (binding = 1) uniform sampler2D u_colorTex;
#endif

// What a vertex is, in a_normal.z. Synchronized with SidePoint of line_shape.cpp.
const int kWallAtRoad = 0;
const int kWallAtGround = 1;
const int kBridgeBottom = 2;
const int kRailBottom = 3;
const int kRailTop = 4;
const int kShadow = 5;
const int kMouthBottom = 6;
const int kMouthTop = 7;
const int kFrameBottom = 8;
const int kFrameTop = 9;
const int kNearBottom = 10;
const int kNearTop = 11;
const int kFarBottomLeft = 12;
const int kFarTopLeft = 13;
const int kFarBottomRight = 14;
const int kFarTopRight = 15;
const int kPierBottom = 16;
const int kPierTop = 17;
const int kRoomBottom = 18;
const int kRoomTop = 19;
const int kRoomMiddle = 20;
const int kRoofLamp = 21;

const float kBridgeMetres = 1.0;
// One brightness for a whole side: one that changes over it looks round.
const float kDeckShade = 0.55;
// And one more at the top of the rail. Synchronized with road_side.fsh.glsl.
const float kRailShade = 3.0;
const float kRailMetres = 0.8;
const float kBeamMetres = 2.0;
const float kParapetMetres = 1.0;
const float kFrameScale = 1.14;
// Under a lower one there is no room to see through.
const float kMinPierMetres = 3.0;
// How far one sees into a tunnel, in the half widths of its road.
const float kInsideWidths = 10.0;
const float kMinDistance = 0.05;
const float kSideNear = 0.5;
const float kNearLight = 0.8;
const float kInsideDarkness = 1.7;
const float kMinMouthMetres = 4.0;
// Deeper is a line of a tunnel that ends inside of a mountain, where the next one begins.
const float kMaxMouthMetres = 25.0;
// The tunnel around the camera, when u_interpolation is 0: how far its walls go up over the camera, of the height of the camera over the road.
const float kRoomOverEye = 0.6;
// It is over all layers of the map, and there what is nearer is over what is farther.
const float kRoomDepth = 21000.0;
const float kRoomNearDepth = 24500.0;
const float kRoomNearDistance = 0.1;
const float kLampDepth = 50.0;
const float kRoomDarkness = 0.06;
const float kRoomMetres = 5.0;
const float kRoofMetres = 5.5;
const float kRoofOfEye = 0.15;
// The roof comes down from over the camera, and the road is seen under it up to here on the screen, from -1 to 1.
const float kRoofScreenY = 0.35;
// The road in it is over the map and under the route, see terrainRouteDepth().
const float kRoomFloorDepth = 19500.0;
// Synchronized with road_side.fsh.glsl.
const float kLampShade = 2.0;
// How far beside the camera a tunnel can be to be the one around it, and how much more where it goes elsewhere.
const float kRoomWidths = 1.8;
const float kRoomTurnTexels = 60.0;
// The shadow is wider than the bridge, and the frame than the mouth.
const float kShadowScale = 1.3;

// What is built around a road that is not on the ground: the walls of a cutting, the deck of a ramp or a bridge with
// its piers, rails and shadow, the mouth of a tunnel.
void main()
{
  int point = int(a_normal.z + 0.5);
  bool inside = false;
  vec4 insidePos = vec4(0.0);
  vec2 normal = a_normal.xy;
  vec2 axisPos = (vec4(a_position.xy, 0.0, 1.0) * u_modelView).xy;
  float scale = point == kShadow ? kShadowScale : (point == kFrameBottom || point == kFrameTop ? kFrameScale : 1.0);
  vec2 edgePos = calcLineTransformedAxisPos(axisPos, a_position.xy + normal, u_modelView,
                                            length(normal) * u_lineWidthScale * scale);
  vec2 axis = (vec4(axisPos, 0.0, 1.0) * u_projection).xy;
  vec4 pos = vec4(edgePos, a_position.z, 1.0) * u_projection;
  // The mouth is across the road, and its normal too is the one of the road.
  float direction = terrainDirection(normal);
  vec2 z = terrainRoadZ(u_terrainTex, u_terrainRow0, u_terrainRow1, axis, direction);
  float roadZ = z.x;
  v_shade = vec2(0.0);
  if (u_terrainRow0.w != 0.0)
  {
    // Up is negative, and a unit of the texels is half a metre.
    float metre = 2.0 * abs(u_terrainRow0.w);
    float depth = g_terrainUnder;
    if (point <= kWallAtGround)
    {
      // The other direction of a road is mostly at the same height, and there is nothing between the two. So this is
      // the height beside: right behind the texels of this road.
      vec2 across = pos.xy - axis;
      vec2 texels = vec2(dot(u_terrainRow0.xy, across), dot(u_terrainRow1.xy, across));
      vec2 beside = axis + across * max(1.0, kTerrainBesideTexels / max(length(texels), 0.001));
      vec2 besideZ = terrainRoadZ(u_terrainTex, u_terrainRow0, u_terrainRow1, beside, direction);
      // A road on the ground has no walls, also not beside a cutting: that has its own.
      // And no wall goes below the ground, into a cutting beside, or down from a road that is lower than the ground.
      float groundZ = min(besideZ.x, besideZ.y);
      if (depth > 0.0)
        groundZ = min(groundZ, roadZ);
      groundZ = mix(roadZ, groundZ, smoothstep(0.3, 1.0, abs(depth)));
      // What goes up is a deck on piers, open underneath like the bridge that it leads to.
      if (point == kWallAtGround)
        z.x = min(groundZ, roadZ + kBridgeMetres * metre);
      if (groundZ < roadZ)
        v_shade = vec2(point == kWallAtGround ? 1.0 : 0.4, 1.0);
      else
        v_shade = vec2(kDeckShade, 1.0);
    }
    else if (point == kBridgeBottom)
    {
      z.x = max(roadZ, min(z.y, roadZ + kBridgeMetres * metre));
      v_shade = vec2(kDeckShade, 1.0);
    }
    else if (point <= kRailTop)
    {
      // It begins where the road is well over the ground.
      if (point == kRailTop)
        z.x -= kRailMetres * metre * smoothstep(0.5, 2.5, -depth);
      if (fract(a_normal.z) > 0.1)
        v_shade = vec2(kDeckShade, 1.0);
      else
        v_shade = vec2(point == kRailTop ? kRailShade + 1.0 : kRailShade, 1.0);
    }
    else if (point >= kRoomBottom && u_interpolation > 0.5)
    {
      pos.xy = axis;
    }
    else if (point >= kRoomBottom)
    {
      // The camera is higher than the tunnel is, so its walls go up beside it.
      // The eye is where x, y and w of the transformation are 0.
      mat3 toEye = mat3(u_pivotTransform[0].xyw, u_pivotTransform[1].xyw, u_pivotTransform[2].xyw);
      vec3 eye = -(inverse(toEye) * u_pivotTransform[3].xyw);
      // Not the one of the other direction, which is beside. Where this one turns it may be far from the camera.
      mat2 toTexels = transpose(mat2(u_terrainRow0.xy, u_terrainRow1.xy));
      vec2 across = toTexels * (pos.xy - axis);
      vec2 fromAxis = toTexels * (eye.xy - axis);
      vec2 way = -normalize(toTexels * eye.xy);
      float halfWidth = length(across);
      across /= max(halfWidth, 0.0001);
      // The edges of a lamp are nearer to the middle, see kLampOuter and kLampInner of line_shape.cpp.
      float widths = point != kRoofLamp ? 1.0 : (fract(a_normal.z) > 0.1 ? 1.0 / 0.45 : 1.0 / 0.55);
      inside = abs(dot(fromAxis, across)) <
               kRoomWidths * halfWidth * widths + kRoomTurnTexels * abs(dot(way, across));
      // Over the camera the roof is higher than it is, and ahead it comes down to its height.
      float eyeHeight = max(roadZ - eye.z, kRoomMetres * metre);
      float high = (1.0 + kRoomOverEye) * eyeHeight;
      float low = max(kRoofMetres * metre, kRoofOfEye * eyeHeight);
      // Where the road is at this place of the screen, and the end of the slope on the way from the eye to there. The
      // slope begins over the eye, so nothing of it is between the eye and the road that is nearer.
      mat4 m = u_pivotTransform;
      float seenY = (kRoofScreenY * (m[0].w * eye.x + m[2].w * roadZ + m[3].w) -
                     (m[0].y * eye.x + m[2].y * roadZ + m[3].y)) / (m[1].y - kRoofScreenY * m[1].w);
      float slope = max(seenY - eye.y, 0.001) * (1.0 - min(low / eyeHeight, 0.9));
      float up = mix(high, min(high, low), clamp((axis.y - eye.y) / slope, 0.0, 1.0));
      float roomZ = roadZ;
      bool isPanel = fract(a_normal.z) > 0.1;
      if (point == kRoomBottom)
      {
        v_shade = vec2(isPanel ? 1.25 : 0.85, 1.0);
      }
      else if (point == kRoomMiddle)
      {
        roomZ -= 0.35 * low;
        v_shade = vec2(isPanel ? 1.45 : 0.75, 1.0);
      }
      else
      {
        roomZ -= up;
        v_shade = vec2(point == kRoofLamp ? kLampShade : 0.5, 1.0);
      }
      if (inside)
      {
        insidePos = u_pivotTransform * vec4(pos.xy, roomZ, 1.0);
        bool isFloor = point == kRoomBottom && !isPanel;
        float lampDepth = point == kRoofLamp ? kLampDepth : 0.0;
        float farZ = (vec4(edgePos, isFloor ? kRoomFloorDepth : kRoomDepth + lampDepth, 1.0) * u_projection).z;
        float nearZ = (vec4(edgePos, isFloor ? kRoomFloorDepth : kRoomNearDepth + lampDepth, 1.0) * u_projection).z;
        insidePos.z = farZ * insidePos.w + (nearZ - farZ) * kRoomNearDistance;
        // The same as in applyPivotTransform(), for something that is over everything.
        if (u_terrainRow0.w > 0.0)
          insidePos.z = insidePos.z * kTerrainLayersDepth - (1.0 - 2.5 * kTerrainLayersDepth) * insidePos.w;
#ifdef VULKAN
        insidePos.y = -insidePos.y;
        insidePos.z = 0.5 * (insidePos.z + insidePos.w);
#endif
        if (point != kRoofLamp)
          v_shade.x *= exp(-kRoomDarkness * max(insidePos.w, 0.0));
      }
      else
      {
        pos.xy = axis;
      }
    }
    else if (point >= kPierBottom)
    {
      if (depth > -kMinPierMetres)
        pos.xy = axis;
      z.x = point == kPierBottom ? z.y : roadZ + kBridgeMetres * metre;
      v_shade = vec2((point == kPierBottom ? 0.72 : 0.6) * (fract(a_normal.z) > 0.1 ? 1.2 : 1.0), 1.0);
    }
    else if (point == kShadow)
    {
      if (depth >= -kMinPierMetres)
        pos.xy = axis;
      z.x = z.y;
      v_shade = vec2(0.0, 0.5 * clamp(-0.25 * (depth + kMinPierMetres), 0.0, 1.0));
    }
    else
    {
      // The nearer one is over the farther one.
      // And the dark is over the frame, the inside over the dark.
      float over = point >= kNearBottom ? 2.0 : (point >= kFrameBottom ? 0.0 : 1.0);
      pos.z = (vec4(edgePos, a_position.z + over - 8.0 * axis.y, 1.0) * u_projection).z;
      float topZ = z.y + min(kBeamMetres * metre, 0.25 * (roadZ - z.y));
      if (depth <= kMinMouthMetres || depth >= kMaxMouthMetres)
        pos.xy = axis;
      else if (point == kMouthTop)
        z.x = topZ;
      else if (point == kFrameTop)
        z.x = z.y - kParapetMetres * metre;
      v_shade = vec2(point >= kFrameBottom ? 1.2 : 0.1, 1.0);
      if (point >= kNearBottom)
      {
        insidePos = applyPivotTransform(pos, u_pivotTransform, roadZ);
        vec4 top = applyPivotTransform(pos, u_pivotTransform, topZ);
        inside = pos.xy != axis && min(insidePos.w, top.w) > kMinDistance;
        if (!inside)
          pos.xy = axis;
      }
      if (inside)
      {
        float w = insidePos.w;
        insidePos /= w;
        vec4 top = applyPivotTransform(pos, u_pivotTransform, topZ);
        vec2 up = top.xy / top.w - insidePos.xy;
        float light = kNearLight;
        if (point == kNearTop)
        {
          insidePos.xy += up;
        }
        else if (point >= kFarBottomLeft)
        {
          // Into the tunnel: what is seen of the floor and the walls ends where the top of the mouth covers it.
          vec2 inward = (point >= kFarBottomRight ? -1.0 : 1.0) * vec2(normal.y, -normal.x);
          vec2 way = calcLineTransformedAxisPos(axisPos, a_position.xy + inward, u_modelView,
                                                kInsideWidths * length(normal) * u_lineWidthScale) - axisPos;
          vec4 farPos = vec4(edgePos + way, a_position.z, 1.0) * u_projection;
          vec4 farBottom = applyPivotTransform(farPos, u_pivotTransform, roadZ);
          vec4 farTop = applyPivotTransform(farPos, u_pivotTransform, topZ);
          vec4 otherSide = applyPivotTransform(vec4(2.0 * axisPos - edgePos, a_position.z, 1.0) * u_projection,
                                               u_pivotTransform, roadZ);
          // The far points in the plane of the mouth: from this side to the other one, and up.
          mat2 mouth = mat2(otherSide.xy / otherSide.w - insidePos.xy, up);
          // Next to the eye or behind it, and from behind, nothing is seen inside.
          float share = 0.0;
          if (min(otherSide.w, min(farBottom.w, farTop.w)) > kMinDistance && abs(determinant(mouth)) > 1.0e-7)
          {
            mat2 toMouth = inverse(mouth);
            vec2 seen = toMouth * (farBottom.xy / farBottom.w - insidePos.xy);
            if (seen.y > 0.0)
            {
              share = min(1.0, 1.0 / seen.y);
              seen = vec2(clamp(seen.x * share, 0.0, 1.0), min(seen.y, 1.0));
              if (point == kFarTopLeft || point == kFarTopRight)
                seen.y = clamp((toMouth * (farTop.xy / farTop.w - insidePos.xy)).y, seen.y, 1.0);
              insidePos.xy += mouth * seen;
            }
          }
          // How far it is on the way, and the darker.
          light *= exp(-kInsideDarkness * share * w / max(farBottom.w - share * (farBottom.w - w), 0.001));
        }
        v_shade.x = light * (fract(a_normal.z) > 0.1 ? 0.75 : 1.0);
      }
    }
    if (point <= kRailTop)
    {
      // As deep as a road that is far from the ground: the round joins of this road have corners that are not seen, and
      // that would cut a wall whose depth changes along the ramp.
      float sideDepth = terrainRampDepth(a_position.z, u_terrainRow0, 2.0) + terrainRaisedDepth(depth);
      // The nearer of two sides is over the farther one: the two directions of a road are often beside each other.
      float distance = (u_pivotTransform * vec4(pos.xy, z.x, 1.0)).w;
      sideDepth += (a_position.z < kTerrainLayerDepth ? 4.0 : 12.0) * kSideNear / max(distance, kSideNear);
      pos.z = (vec4(edgePos, sideDepth, 1.0) * u_projection).z;
    }
  }
  else
  {
    pos.xy = axis;
  }
#ifdef ENABLE_VTF
  v_color = texture(u_colorTex, a_colorTexCoord);
#else
  v_colorTexCoord = a_colorTexCoord;
#endif
  gl_Position = inside ? insidePos : applyPivotTransform(pos, u_pivotTransform, z.x);
}

package com.coolplayer.android;

/** Damped spring described by response time (seconds) and damping ratio; keeps its speed when retargeted. */
final class Spring {
  float value, velocity, target;
  private float stiffness, friction;

  Spring(float response, float damping) { tune(response, damping); }

  void tune(float response, float damping) {
    float speed = (float) (2 * Math.PI / response);
    stiffness = speed * speed;
    friction = 2 * damping * speed;
  }

  void snap(float to) {
    value = target = to;
    velocity = 0;
  }

  /** Advances by dt seconds; false once it rests within the given distance of its target. */
  boolean step(float dt, float rest) {
    for (float left = dt; left > 0; left -= 1 / 240f) {
      float h = Math.min(left, 1 / 240f);
      velocity += (-stiffness * (value - target) - friction * velocity) * h;
      value += velocity * h;
    }
    if (Math.abs(value - target) < rest && Math.abs(velocity) < rest * 24) {
      snap(target);
      return false;
    }
    return true;
  }
}

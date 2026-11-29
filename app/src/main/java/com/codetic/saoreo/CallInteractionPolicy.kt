package com.codetic.saoreo

internal fun useCallProximity(active: Boolean, audioOnly: Boolean, camera: Boolean, sharing: Boolean, earpiece: Boolean): Boolean =
    active && audioOnly && !camera && !sharing && earpiece

internal fun VideoUpgrade.canAnswer(id: String, incoming: Boolean, now: Long): Boolean =
    this.id == id && this.incoming == incoming && now < until

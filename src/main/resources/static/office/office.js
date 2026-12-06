/*
 * The office: a project's agents as figures in rooms, and every project as a floor of a building.
 * The server decides who is in which room and says so over one open connection; this only draws
 * it. A figure whose room changes walks there. Everything is measured in "scene pixels": the
 * scene is 320 across and is scaled up by a whole number, so the pixel art stays crisp.
 *
 * This is the one script in the app that is more than a small widget. It needs no build step.
 */
(function (root) {
  "use strict";

  var sprites = root.Office.sprites;
  var WIDTH = 320, OFFICE_HEIGHT = 200, FLOOR_HEIGHT = 62, ROOF = 14;
  var HALL = 100;          // the corridor figures walk along, as a y in the office
  var SPEED = 48;          // scene pixels a second
  var STILL = root.matchMedia && root.matchMedia("(prefers-reduced-motion: reduce)").matches;

  var COLOUR = {
    floor: "#e9e4d8", floorLine: "#d9d3c4", wall: "#cfc8b8", bedroom: "#d9d5ea", coffee: "#f1e2c6",
    sickbay: "#f3dada", wood: "#a9814f", woodDark: "#7d5c36", bed: "#8a84c9", blanket: "#b9b3e6",
    pillow: "#f7f5fd", paper: "#ffffff", ink: "#2a2a33", soft: "#6b6a64", card: "#f4f1ea",
    busy: "#378add", screen: "#23232b", glow: "#7fd4a0", red: "#d14b43", machine: "#5f5e5a",
    roof: "#8b5e4b", sky: "transparent"
  };

  /** The rooms of one project's office: where things stand, and where a figure in each room goes. */
  function officeLayout() {
    return {
      height: OFFICE_HEIGHT,
      spot: function (figure, index, scene) {
        switch (figure.room) {
          case "bedroom":
            return { x: 5, y: 28 + (index % 4) * 44, pose: "asleep" };
          case "desks":
            return { x: deskX(index, scene.desks) + 12, y: 124, pose: "type" };
          case "coffee":
            return { x: 254 + (index % 3) * 18, y: 40 + Math.floor(index / 3) * 26, pose: "front" };
          case "sickbay":
            return { x: 254 + (index % 3) * 20, y: 150 - Math.floor(index / 3) * 26, pose: "slumped" };
          default:
            return { x: columnX(figure.column, scene.board, index), y: 62, pose: "back" };
        }
      },
      route: function (from, to) {
        return [{ x: from.x, y: HALL }, { x: to.x, y: HALL }, to];
      },
      handOver: function (column, scene) {
        return { x: columnX(column, scene.board, 0), y: 62 };
      }
    };
  }

  /** One project as a floor of the building: the same rooms, side by side on one line. */
  function floorLayout(top) {
    var feet = top + FLOOR_HEIGHT - 30;
    var start = { bedroom: 8, board: 86, desks: 150, coffee: 226, sickbay: 276 };
    return {
      top: top,
      spot: function (figure, index) {
        var x = (start[figure.room] === undefined ? start.board : start[figure.room]) + (index % 4) * 15;
        var pose = { bedroom: "asleep", desks: "type", sickbay: "slumped", coffee: "front" }[figure.room] || "back";
        return { x: x, y: figure.room === "bedroom" ? feet + 8 : feet, pose: pose };
      },
      route: function (from, to) {
        return [{ x: to.x, y: from.y }, to];
      }
    };
  }

  function deskX(index, desks) {
    var count = Math.max(desks, index + 1), width = 44, gap = 10;
    var left = 160 - (count * width + (count - 1) * gap) / 2;
    return left + index * (width + gap);
  }

  /** Where a figure stands at the wall board: under its own column. */
  function columnX(column, board, fallback) {
    var at = board.findIndex(function (one) { return one.name === column; });
    if (at < 0 || !board.length) {
      return 90 + (fallback % 8) * 18;
    }
    var width = 152 / board.length;
    return Math.round(84 + width * at + width / 2 - 8);
  }

  /** A figure on the canvas: where it is, where it is going, and how it looks. */
  function Walker(figure) {
    this.id = figure.agentId;
    this.palette = sprites.paletteFor(figure.name);
    this.figure = figure;
    this.x = null;
    this.y = null;
    this.path = [];
    this.pose = "front";
    this.facing = "front";
    this.carrying = null;
    this.errands = [];
  }

  Walker.prototype.goTo = function (spot, layout) {
    var heading = this.path.length ? this.path[this.path.length - 1] : { x: this.x, y: this.y };
    var same = heading.x === spot.x && heading.y === spot.y;
    this.rest = spot;
    if (same && this.x !== null) {
      return; // already there, or already on its way there
    }
    if (this.x === null || STILL) {
      this.x = spot.x;
      this.y = spot.y;
      this.path = [];
      return;
    }
    if (this.errands.length) {
      return; // it is on its way somewhere with a card; it heads for its spot afterwards
    }
    this.path = layout.route({ x: this.x, y: this.y }, spot);
  };

  /** Sends the figure to the board with an issue in its hands before it goes where it belongs. */
  Walker.prototype.carry = function (label, to, layout) {
    if (this.x === null || STILL) {
      return;
    }
    this.carrying = label;
    this.errands = [to];
    this.path = layout.route({ x: this.x, y: this.y }, to);
    this.layout = layout;
  };

  Walker.prototype.step = function (seconds) {
    var left = SPEED * seconds;
    while (left > 0 && this.path.length) {
      var next = this.path[0], dx = next.x - this.x, dy = next.y - this.y;
      var distance = Math.abs(dx) + Math.abs(dy);
      if (distance <= left) {
        this.x = next.x;
        this.y = next.y;
        this.path.shift();
        left -= distance;
      } else if (dx !== 0) {
        this.x += Math.sign(dx) * left;
        this.facing = dx > 0 ? "right" : "left";
        left = 0;
      } else {
        this.y += Math.sign(dy) * left;
        this.facing = dy > 0 ? "front" : "back";
        left = 0;
      }
    }
    if (!this.path.length && this.errands.length) {
      this.errands.shift();
      this.carrying = null;
      this.path = this.layout.route({ x: this.x, y: this.y }, this.rest);
    }
  };

  /** Which frame to draw now. `beat` counts up a few times a second. */
  Walker.prototype.frame = function (beat) {
    if (this.path.length) {
      var foot = beat % 2 ? "1" : "2";
      if (this.facing === "left" || this.facing === "right") {
        return { name: "sideWalk" + foot, mirrored: this.facing === "left" };
      }
      return { name: this.facing + "Walk" + foot, mirrored: false };
    }
    var pose = this.rest ? this.rest.pose : "front";
    return { name: pose === "type" ? "type" + (beat % 2 ? "1" : "2") : pose, mirrored: false };
  };

  /** One drawing: an office, or a building of floors. */
  function Scene(holder, kind, base) {
    this.holder = holder;
    this.kind = kind;
    this.base = base;
    this.canvas = holder.querySelector("canvas") || holder.appendChild(document.createElement("canvas"));
    this.context = this.canvas.getContext("2d");
    this.walkers = {};
    this.floors = [];
    this.board = [];
    this.desks = 2;
    this.seen = {};        // hand-overs already acted out
    this.first = true;
    this.beat = 0;
    this.scale = 1;
    this.last = 0;
    this.running = false;
  }

  Scene.prototype.start = function () {
    if (this.running) {
      return;
    }
    this.running = true;
    var scene = this;
    this.feed = new EventSource(this.base + "/feed");
    if (this.kind === "office") {
      this.feed.addEventListener("figures", function (event) { scene.office(JSON.parse(event.data)); });
      this.readBoard();
      this.boardTimer = setInterval(function () { scene.readBoard(); }, 30000);
    } else {
      this.feed.addEventListener("floors", function (event) { scene.building(JSON.parse(event.data)); });
    }
    this.canvas.addEventListener("click", function (event) { scene.click(event); });
    this.canvas.addEventListener("mousemove", function (event) {
      scene.canvas.style.cursor = scene.under(event) ? "pointer" : "default";
    });
    root.addEventListener("resize", function () { scene.fit(); });
    this.fit();
    requestAnimationFrame(function tick(now) {
      scene.draw(now);
      requestAnimationFrame(tick);
    });
  };

  Scene.prototype.readBoard = function () {
    var scene = this;
    fetch(this.base + "/board").then(function (answer) { return answer.json(); }).then(function (columns) {
      scene.board = columns;
      scene.place();
    }).catch(function () { /* the wall stays as it was */ });
  };

  /** A project's office was told who is where. */
  Scene.prototype.office = function (told) {
    var scene = this, layout = this.layout || (this.layout = officeLayout());
    this.desks = told.desks;
    this.floors = [{ layout: layout, figures: told.figures, url: null, project: null }];
    var moved = this.place();
    told.handOvers.forEach(function (handOver) {
      if (!scene.seen[handOver.id]) {
        scene.seen[handOver.id] = true;
        var walker = scene.walkers[handOver.agentId];
        if (walker && !scene.first) {
          walker.carry("#" + handOver.issue + " → " + handOver.column, layout.handOver(handOver.column, scene), layout);
          moved = true;
        }
      }
    });
    if (moved && !this.first) {
      setTimeout(function () { scene.readBoard(); }, 1500); // something happened: the wall may have changed
    }
    this.first = false;
  };

  /** The building was told who is where on every floor. */
  Scene.prototype.building = function (floors) {
    this.floors = floors.map(function (floor, index) {
      return { layout: floorLayout(ROOF + index * FLOOR_HEIGHT), figures: floor.figures, url: floor.url,
        project: floor.project };
    });
    this.fit();
    this.place();
    this.first = false;
  };

  /** Sends every figure to its spot. Answers whether any of them changed rooms. */
  Scene.prototype.place = function () {
    var scene = this, alive = {}, moved = false;
    this.floors.forEach(function (floor) {
      // Whoever stays in a room keeps its place there: nobody changes desks because a neighbour left.
      var taken = {};
      floor.figures.forEach(function (figure) {
        var walker = scene.walkers[figure.agentId];
        if (walker && walker.place !== undefined && walker.figure.room === figure.room) {
          (taken[figure.room] = taken[figure.room] || {})[walker.place] = true;
        }
      });
      floor.figures.forEach(function (figure) {
        var walker = scene.walkers[figure.agentId] || (scene.walkers[figure.agentId] = new Walker(figure));
        var stays = walker.place !== undefined && walker.figure.room === figure.room;
        moved = moved || walker.figure.room !== figure.room;
        if (!stays) {
          var room = taken[figure.room] = taken[figure.room] || {};
          walker.place = 0;
          while (room[walker.place]) {
            walker.place++;
          }
          room[walker.place] = true;
        }
        walker.figure = figure;
        walker.floor = floor;
        walker.goTo(floor.layout.spot(figure, walker.place, scene), floor.layout);
        alive[figure.agentId] = true;
      });
    });
    Object.keys(this.walkers).forEach(function (id) {
      if (!alive[id]) {
        delete scene.walkers[id];
      }
    });
    this.describe();
    return moved;
  };

  /** The same facts as words, for whoever cannot see the drawing. */
  Scene.prototype.describe = function () {
    var words = { bedroom: "asleep", board: "at the board", desks: "working", coffee: "waiting", sickbay: "needs you" };
    var all = [];
    this.floors.forEach(function (floor) {
      floor.figures.forEach(function (figure) {
        all.push((floor.project ? floor.project + ": " : "") + figure.name + " " + (words[figure.room] || figure.room));
      });
    });
    this.canvas.setAttribute("role", "img");
    this.canvas.setAttribute("aria-label", all.length ? all.join("; ") : "Nobody is here.");
  };

  Scene.prototype.height = function () {
    return this.kind === "office" ? OFFICE_HEIGHT : ROOF + Math.max(1, this.floors.length) * FLOOR_HEIGHT;
  };

  /** Sizes the canvas so that one scene pixel is a whole number of screen pixels. */
  Scene.prototype.fit = function () {
    var density = root.devicePixelRatio || 1;
    var available = this.holder.clientWidth || 640;
    this.scale = Math.max(1, Math.floor(available * density / WIDTH));
    this.canvas.width = WIDTH * this.scale;
    this.canvas.height = this.height() * this.scale;
    this.canvas.style.width = (WIDTH * this.scale / density) + "px";
    this.canvas.style.height = (this.height() * this.scale / density) + "px";
  };

  Scene.prototype.rect = function (colour, x, y, width, height) {
    this.context.fillStyle = colour;
    this.context.fillRect(Math.round(x * this.scale), Math.round(y * this.scale),
        Math.round(width * this.scale), Math.round(height * this.scale));
  };

  Scene.prototype.text = function (words, x, y, colour, size, align, bold) {
    var context = this.context;
    context.font = (bold ? "600 " : "") + Math.round(size * this.scale) + "px system-ui, -apple-system, sans-serif";
    context.textAlign = align || "left";
    context.textBaseline = "top";
    context.fillStyle = colour;
    context.fillText(words, Math.round(x * this.scale), Math.round(y * this.scale));
  };

  /** Words cut to fit a width given in scene pixels. */
  Scene.prototype.cut = function (words, width, size) {
    var context = this.context;
    context.font = Math.round(size * this.scale) + "px system-ui, -apple-system, sans-serif";
    if (context.measureText(words).width <= width * this.scale) {
      return words;
    }
    while (words.length > 1 && context.measureText(words + "…").width > width * this.scale) {
      words = words.slice(0, -1);
    }
    return words + "…";
  };

  /** A speech bubble with its tail at x, y. */
  Scene.prototype.bubble = function (lines, x, y, edge) {
    var scene = this, size = 4.4, width = 0;
    lines = lines.map(function (line) { return scene.cut(line, 104, size); });
    this.context.font = Math.round(size * this.scale) + "px system-ui, -apple-system, sans-serif";
    lines.forEach(function (line) { width = Math.max(width, scene.context.measureText(line).width / scene.scale); });
    var height = lines.length * 5.6 + 3, left = Math.min(Math.max(2, x - width / 2 - 3), WIDTH - width - 8);
    var top = y - height - 3;
    this.rect(edge, left - 1, top - 1, width + 8, height + 2);
    this.rect(COLOUR.paper, left, top, width + 6, height);
    this.rect(edge, x - 1, top + height, 3, 2);
    lines.forEach(function (line, at) {
      scene.text(line, left + 3, top + 1.6 + at * 5.6, at === 0 ? COLOUR.ink : COLOUR.soft, size, "left", at === 0);
    });
  };

  Scene.prototype.draw = function (now) {
    if (document.hidden || !this.canvas.offsetParent) {
      this.last = now;
      return; // nobody is looking
    }
    var seconds = Math.min(0.1, (now - (this.last || now)) / 1000), scene = this;
    this.last = now;
    this.beat = Math.floor(now / 190);
    Object.keys(this.walkers).forEach(function (id) { scene.walkers[id].step(seconds); });
    this.context.clearRect(0, 0, this.canvas.width, this.canvas.height);
    this.context.imageSmoothingEnabled = false;
    if (this.kind === "office") {
      this.drawOffice();
    } else {
      this.drawBuilding();
    }
  };

  Scene.prototype.sorted = function (floor) {
    var scene = this;
    return Object.keys(this.walkers).map(function (id) { return scene.walkers[id]; })
        .filter(function (walker) { return !floor || walker.floor === floor; })
        .sort(function (one, other) { return one.y - other.y || one.id - other.id; });
  };

  Scene.prototype.figure = function (walker) {
    var frame = walker.frame(this.beat);
    sprites.draw(this.context, frame.name, Math.round(walker.x) * this.scale, Math.round(walker.y) * this.scale,
        this.scale, walker.palette, frame.mirrored);
    if (walker.carrying) {
      this.rect(COLOUR.ink, walker.x + 11, walker.y + 13, 8, 7);
      this.rect(COLOUR.paper, walker.x + 12, walker.y + 14, 6, 5);
    }
  };

  Scene.prototype.drawOffice = function () {
    var scene = this, floor = this.floors[0], figures = floor ? floor.figures : [];
    this.rect(COLOUR.floor, 0, 0, WIDTH, OFFICE_HEIGHT);
    for (var line = 20; line < OFFICE_HEIGHT; line += 20) {
      this.rect(COLOUR.floorLine, 72, line, 176, 0.5);
    }
    this.rect(COLOUR.bedroom, 0, 0, 72, OFFICE_HEIGHT);
    this.rect(COLOUR.coffee, 248, 0, 72, 100);
    this.rect(COLOUR.sickbay, 248, 100, 72, 100);
    this.rect(COLOUR.wall, 72, 0, 1, HALL - 12);
    this.rect(COLOUR.wall, 72, HALL + 26, 1, OFFICE_HEIGHT);
    this.rect(COLOUR.wall, 247, 0, 1, HALL - 12);
    this.rect(COLOUR.wall, 247, HALL + 26, 1, OFFICE_HEIGHT);
    this.rect(COLOUR.wall, 248, 100, 72, 1);
    this.text("Bedroom", 5, 4, COLOUR.soft, 4.6, "left", true);
    this.text("Coffee corner", 252, 4, COLOUR.soft, 4.6, "left", true);
    this.text("Sick bay", 252, 105, COLOUR.soft, 4.6, "left", true);
    this.wallBoard();

    // beds, with whoever is in them
    var sleepers = this.sorted().filter(function (walker) { return walker.figure.room === "bedroom"; });
    var beds = Math.max(4, sleepers.length);
    for (var bed = 0; bed < Math.min(beds, 4); bed++) {
      var top = 26 + bed * 44;
      this.rect(COLOUR.woodDark, 4, top - 1, 62, 22);
      this.rect(COLOUR.bed, 5, top, 60, 20);
      this.rect(COLOUR.pillow, 6, top + 2, 16, 16);
    }
    // coffee machine and sick-bay cross
    this.rect(COLOUR.machine, 300, 16, 14, 22);
    this.rect(COLOUR.screen, 303, 28, 8, 6);
    this.rect(COLOUR.glow, 304, 19, 3, 2);
    this.rect(COLOUR.paper, 300, 112, 14, 14);
    this.rect(COLOUR.red, 305, 114, 4, 10);
    this.rect(COLOUR.red, 302, 117, 10, 4);
    this.rect(COLOUR.woodDark, 252, 172, 62, 4);

    var seated = {};
    this.sorted().forEach(function (walker) {
      var resting = !walker.path.length, room = walker.figure.room;
      if (resting && room === "desks") {
        seated[walker.id] = walker; // drawn with its desk, so the desk hides its legs
        return;
      }
      scene.figure(walker);
      if (resting && room === "bedroom") {
        scene.rect(COLOUR.blanket, walker.x + 17, walker.y, 43, 18);
        scene.zzz(walker.x + 14, walker.y - 4);
      }
    });
    // desks, each with whoever sits at it
    var working = figures.filter(function (figure) { return figure.room === "desks"; });
    var highest = working.reduce(function (most, figure) {
      var walker = scene.walkers[figure.agentId];
      return Math.max(most, walker && walker.place !== undefined ? walker.place + 1 : 0);
    }, 0);
    for (var desk = 0; desk < Math.max(this.desks, highest); desk++) {
      var x = deskX(desk, this.desks), sitter = null;
      Object.keys(seated).forEach(function (id) {
        if (seated[id].place === desk) {
          sitter = seated[id];
        }
      });
      if (sitter) {
        this.figure(sitter);
      }
      this.rect(COLOUR.woodDark, x, 141, 44, 13);
      this.rect(COLOUR.wood, x, 141, 44, 4);
      this.rect(COLOUR.screen, x + 30, 131, 12, 10);
      this.rect(sitter && this.beat % 2 ? COLOUR.glow : COLOUR.soft, x + 32, 133, 8, 2);
      this.rect(COLOUR.woodDark, x + 2, 154, 3, 8);
      this.rect(COLOUR.woodDark, x + 39, 154, 3, 8);
      var has = sitter && sitter.figure;
      if (has && has.phone) {
        // the run's phone, lying on the desk, its screen lit while the agent works it
        this.rect(COLOUR.screen, x + 21, 135, 5, 8);
        this.rect(this.beat % 2 ? COLOUR.glow : COLOUR.busy, x + 22, 136, 3, 5);
      }
      if (has && has.database) {
        // the run's database: a small drum beside the desk
        this.rect(COLOUR.machine, x - 7, 146, 6, 14);
        this.rect(COLOUR.soft, x - 7, 149, 6, 1);
        this.rect(COLOUR.soft, x - 7, 153, 6, 1);
        this.rect(this.beat % 2 ? COLOUR.glow : COLOUR.soft, x - 5, 157, 2, 1);
      }
    }
    // names and what each is up to
    this.sorted().forEach(function (walker) {
      var figure = walker.figure, resting = !walker.path.length;
      var below = figure.room === "desks" && resting ? 164 : walker.y + (figure.room === "bedroom" && resting ? 20 : 25);
      var middle = figure.room === "bedroom" && resting ? 35 : walker.x + 8;
      scene.text(scene.cut(figure.name, 66, 4.4), middle, below, COLOUR.ink, 4.4, "center", true);
      if (!resting) {
        if (walker.carrying) {
          scene.bubble([walker.carrying], walker.x + 8, walker.y, COLOUR.busy);
        }
        return;
      }
      if (figure.room === "desks") {
        scene.bubble([(figure.issue ? "#" + figure.issue : "A job"), figure.bubble || "Starting…"], walker.x + 8,
            walker.y, COLOUR.busy);
      } else if (figure.room === "coffee") {
        scene.bubble([figure.note], walker.x + 8, walker.y, COLOUR.wood);
      } else if (figure.room === "sickbay") {
        scene.bubble(["Needs you", figure.note], walker.x + 8, walker.y + 6, COLOUR.red);
      } else if (figure.room === "bedroom") {
        scene.text(scene.cut(figure.note, 66, 3.8), 35, below + 5.4, COLOUR.soft, 3.8, "center");
      }
    });
  };

  Scene.prototype.zzz = function (x, y) {
    var phase = this.beat % 6;
    this.text("z", x + phase * 0.6, y - phase * 1.2, COLOUR.bed, 4 + (phase % 3), "left", true);
  };

  /** The project's real board on the wall: its columns, its cards, and the one being worked on. */
  Scene.prototype.wallBoard = function () {
    var scene = this, columns = this.board;
    this.rect(COLOUR.wall, 82, 8, 156, 50);
    this.rect(COLOUR.paper, 83, 9, 154, 48);
    if (!columns.length) {
      this.text("No board to show", 160, 28, COLOUR.soft, 4.6, "center");
      return;
    }
    var width = 152 / columns.length;
    columns.forEach(function (column, at) {
      var left = 84 + at * width;
      scene.rect(COLOUR.card, left + 0.5, 10, width - 1, 46);
      scene.text(scene.cut(column.name, width - 2, 3.6), left + width / 2, 11, COLOUR.ink, 3.6, "center", true);
      column.cards.slice(0, 5).forEach(function (card, row) {
        var busy = card.note === "running";
        scene.rect(busy ? COLOUR.busy : COLOUR.wall, left + 1.5, 17 + row * 7.4, width - 3, 6.4);
        scene.rect(COLOUR.paper, left + 2, 17.5 + row * 7.4, width - 4, 5.4);
        scene.text(scene.cut(card.label, width - 5, 3.4), left + 3, 18.2 + row * 7.4, busy ? COLOUR.busy : COLOUR.soft, 3.4);
      });
      if (column.cards.length > 5) {
        scene.text("+" + (column.cards.length - 5), left + width / 2, 52, COLOUR.soft, 3, "center");
      }
    });
  };

  Scene.prototype.drawBuilding = function () {
    var scene = this;
    if (!this.floors.length) {
      return;
    }
    this.rect(COLOUR.roof, 10, 4, WIDTH - 20, ROOF - 4);
    this.rect(COLOUR.roof, 0, ROOF - 5, WIDTH, 5);
    this.floors.forEach(function (floor) {
      var top = floor.layout.top, feet = top + FLOOR_HEIGHT - 6;
      scene.rect(COLOUR.floor, 0, top, WIDTH, FLOOR_HEIGHT);
      scene.rect(COLOUR.bedroom, 0, top, 76, FLOOR_HEIGHT);
      scene.rect(COLOUR.coffee, 218, top, 50, FLOOR_HEIGHT);
      scene.rect(COLOUR.sickbay, 268, top, 52, FLOOR_HEIGHT);
      scene.rect(COLOUR.woodDark, 0, feet, WIDTH, 6);
      scene.rect(COLOUR.wall, 0, top, WIDTH, 1);
      scene.text(scene.cut(floor.project, 200, 4.8), 5, top + 4, COLOUR.ink, 4.8, "left", true);
      scene.rect(COLOUR.wall, 84, top + 14, 50, 14);       // a small board on the wall
      scene.rect(COLOUR.paper, 85, top + 15, 48, 12);
      for (var column = 0; column < 4; column++) {
        scene.rect(COLOUR.card, 86 + column * 12, top + 16, 10, 10);
      }
      scene.rect(COLOUR.machine, 256, feet - 20, 8, 20);    // coffee machine
      scene.rect(COLOUR.paper, 306, top + 14, 9, 9);        // sick-bay cross
      scene.rect(COLOUR.red, 309.5, top + 15, 2, 7);
      scene.rect(COLOUR.red, 307, top + 17.5, 7, 2);
      var walkers = scene.sorted(floor);
      walkers.forEach(function (walker) {
        var resting = !walker.path.length, room = walker.figure.room;
        if (resting && room === "bedroom") {
          scene.rect(COLOUR.bed, walker.x + 1, feet - 12, 14, 12);
          scene.rect(COLOUR.pillow, walker.x + 2, feet - 22, 12, 11);
        }
        scene.figure(walker);
        if (resting && room === "bedroom") {
          scene.rect(COLOUR.blanket, walker.x + 1, feet - 9, 14, 9);
          scene.zzz(walker.x + 9, walker.y - 4);
        }
        if (resting && room === "desks") {
          scene.rect(COLOUR.woodDark, walker.x - 2, feet - 13, 20, 13);
          scene.rect(COLOUR.wood, walker.x - 2, feet - 13, 20, 3);
          scene.rect(scene.beat % 2 ? COLOUR.glow : COLOUR.soft, walker.x + 4, feet - 8, 8, 2);
        }
        if (resting && room === "sickbay") {
          scene.rect(COLOUR.red, walker.x + 6, walker.y + 1, 3, 4);
        }
      });
    });
  };

  /** The figure, or the floor, under the pointer. */
  Scene.prototype.under = function (event) {
    var box = this.canvas.getBoundingClientRect();
    var x = (event.clientX - box.left) / box.width * WIDTH, y = (event.clientY - box.top) / box.height * this.height();
    var hit = this.sorted().reverse().find(function (walker) {
      return x >= walker.x && x <= walker.x + 16 && y >= walker.y && y <= walker.y + 26;
    });
    if (hit && this.kind === "office") {
      return hit.figure.url;
    }
    var floor = this.floors.find(function (one) {
      return one.url && y >= one.layout.top && y < one.layout.top + FLOOR_HEIGHT;
    });
    return floor ? floor.url : null;
  };

  Scene.prototype.click = function (event) {
    var url = this.under(event);
    if (url) {
      root.location.href = url;
    }
  };

  /** "Board" and "Office" as two views of one thing. The choice is remembered on this machine. */
  function views(switcher) {
    var buttons = switcher.querySelectorAll("[data-view]");
    function show(view) {
      buttons.forEach(function (button) { button.classList.toggle("on", button.dataset.view === view); });
      document.querySelectorAll("[data-view-of]").forEach(function (panel) {
        panel.hidden = panel.dataset.viewOf !== view;
        var office = !panel.hidden && panel.querySelector("[data-office]");
        if (office) {
          open(office, "office", office.dataset.office);
        }
      });
      try {
        root.localStorage.setItem("geschaeftsfuehrer.view", view);
      } catch (refused) { /* private windows may refuse; the choice just is not kept */ }
    }
    buttons.forEach(function (button) { button.addEventListener("click", function () { show(button.dataset.view); }); });
    var kept = null;
    try {
      kept = root.localStorage.getItem("geschaeftsfuehrer.view");
    } catch (refused) { /* as above */ }
    show(kept === "office" ? "office" : "board");
  }

  function open(holder, kind, base) {
    if (!holder.scene) {
      holder.scene = new Scene(holder, kind, base);
    }
    holder.scene.start();
    holder.scene.fit();
  }

  function begin() {
    var switcher = document.querySelector("[data-views]");
    if (switcher) {
      views(switcher);
    } else {
      document.querySelectorAll("[data-office]").forEach(function (holder) { open(holder, "office", holder.dataset.office); });
    }
    document.querySelectorAll("[data-building]").forEach(function (holder) {
      open(holder, "building", holder.dataset.building);
    });
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", begin);
  } else {
    begin();
  }
})(window);

/*
 * The figures in the office. Each frame is a grid, 16 across and 24 down, one letter per pixel:
 *   . nothing   o outline   s skin   h hair   c shirt   d shirt, shaded   p trousers   b shoes   e eye   w white
 * One figure, coloured anew for every agent from its name, so an agent always looks the same.
 * Walking left is walking right, mirrored. To add a pose, add a grid; the test checks its size.
 */
(function (root) {
  "use strict";

  var WIDTH = 16, HEIGHT = 24;

  var frames = {
    front: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhsssshho...",
      "...ohssssssho...",
      "...ossessesso...",
      "...ossessesso...",
      "...osssssssso...",
      "....osssssso....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "...osdccccdso...",
      "....occcccco....",
      "....oppppppo....",
      "....oppooppo....",
      "....oppooppo....",
      "....obboobbo....",
      "....oooooooo....",
      "................"
    ],
    frontWalk1: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhsssshho...",
      "...ohssssssho...",
      "...ossessesso...",
      "...ossessesso...",
      "...osssssssso...",
      "....osssssso....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "...osdccccdso...",
      "....occcccco....",
      "....oppppppo....",
      "....oppooppo....",
      "....oppoobbo....",
      "....obbo.oo.....",
      "....oooo........",
      "................"
    ],
    frontWalk2: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhsssshho...",
      "...ohssssssho...",
      "...ossessesso...",
      "...ossessesso...",
      "...osssssssso...",
      "....osssssso....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "...osdccccdso...",
      "....occcccco....",
      "....oppppppo....",
      "....oppooppo....",
      "....obbooppo....",
      ".....oo.obbo....",
      "........oooo....",
      "................"
    ],
    side: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhsssso...",
      "...ohhhssssso...",
      "...ohhhssseso...",
      "...ohhhssseso...",
      "...ohhsssssso...",
      "....ohssssso....",
      ".....oooooo.....",
      ".....occcco.....",
      ".....ocddco.....",
      ".....ocddco.....",
      ".....ocssco.....",
      ".....occcco.....",
      ".....oppppo.....",
      ".....oppppo.....",
      ".....oppppo.....",
      ".....obbbbbo....",
      ".....ooooooo....",
      "................"
    ],
    sideWalk1: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhsssso...",
      "...ohhhssssso...",
      "...ohhhssseso...",
      "...ohhhssseso...",
      "...ohhsssssso...",
      "....ohssssso....",
      ".....oooooo.....",
      ".....occcco.....",
      ".....ocddco.....",
      ".....ocddco.....",
      ".....ocssco.....",
      ".....occcco.....",
      ".....oppppo.....",
      "....oppooppo....",
      "...oppo..oppo...",
      "...obbo..obbbo..",
      "...oooo..ooooo..",
      "................"
    ],
    sideWalk2: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhsssso...",
      "...ohhhssssso...",
      "...ohhhssseso...",
      "...ohhhssseso...",
      "...ohhsssssso...",
      "....ohssssso....",
      ".....oooooo.....",
      ".....occcco.....",
      ".....ocddco.....",
      ".....ocddco.....",
      ".....ocssco.....",
      ".....occcco.....",
      ".....oppppo.....",
      ".....oppppo.....",
      ".....opppbbo....",
      ".....obbboo.....",
      ".....oooo.......",
      "................"
    ],
    back: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "....ohhhhhho....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "...osdccccdso...",
      "....occcccco....",
      "....oppppppo....",
      "....oppooppo....",
      "....oppooppo....",
      "....obboobbo....",
      "....oooooooo....",
      "................"
    ],
    backWalk1: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "....ohhhhhho....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "...osdccccdso...",
      "....occcccco....",
      "....oppppppo....",
      "....oppooppo....",
      "....oppoobbo....",
      "....obbo.oo.....",
      "....oooo........",
      "................"
    ],
    backWalk2: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "....ohhhhhho....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "...osdccccdso...",
      "....occcccco....",
      "....oppppppo....",
      "....oppooppo....",
      "....obbooppo....",
      ".....oo.obbo....",
      "........oooo....",
      "................"
    ],
    type1: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhsssshho...",
      "...ohssssssho...",
      "...ossessesso...",
      "...ossessesso...",
      "...osssssssso...",
      "....osssssso....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "....osccccso....",
      "....occcccco....",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................"
    ],
    type2: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhsssshho...",
      "...ohssssssho...",
      "...ossessesso...",
      "...ossessesso...",
      "...osssssssso...",
      "....osssssso....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "....ocsccsco....",
      "....occcccco....",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................"
    ],
    asleep: [
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhsssshho...",
      "...ohssssssho...",
      "...osssssssso...",
      "...osoossooso...",
      "...osssssssso...",
      "....osssssso....",
      ".....oooooo.....",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................",
      "................"
    ],
    slumped: [
      "................",
      "................",
      "................",
      "................",
      "................",
      "................",
      ".....oooooo.....",
      "....ohhhhhho....",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhhhhhhho...",
      "...ohhsssshho...",
      "...osoossooso...",
      "....osssssso....",
      ".....oooooo.....",
      "....occcccco....",
      "...occcccccco...",
      "...ocdccccdco...",
      "...osdccccdso...",
      "....occcccco....",
      "..oppppppppppo..",
      "..obbppppppbbo..",
      "..oooooooooooo.."
    ]
  };

  var SKIN = ["#f2c9a5", "#e0a97f", "#c98e62", "#a0694a", "#f6d7bd"];
  var HAIR = ["#3a2a20", "#1f1f24", "#8a5a2b", "#c9a227", "#b5462f", "#6b6b73"];

  /** A number from a name, the same every time. */
  function hash(name) {
    var number = 7;
    for (var at = 0; at < name.length; at++) {
      number = (number * 31 + name.charCodeAt(at)) >>> 0;
    }
    return number;
  }

  /** The colours an agent is drawn in. Its name decides, so it never changes. */
  function paletteFor(name) {
    var number = hash(name), hue = number % 360;
    return {
      o: "#2a2a33",
      s: SKIN[(number >>> 9) % SKIN.length],
      h: HAIR[(number >>> 13) % HAIR.length],
      c: "hsl(" + hue + " 58% 54%)",
      d: "hsl(" + hue + " 58% 41%)",
      p: "#3f4a6b",
      b: "#2a2a33",
      e: "#23232b",
      w: "#ffffff"
    };
  }

  /**
   * Draws one frame with its top left corner at x, y. Each pixel of the grid becomes a square
   * `scale` pixels wide. `mirrored` flips it left to right.
   */
  function draw(context, name, x, y, scale, palette, mirrored) {
    var frame = frames[name];
    for (var row = 0; row < HEIGHT; row++) {
      var line = frame[row];
      for (var column = 0; column < WIDTH; column++) {
        var colour = palette[line.charAt(mirrored ? WIDTH - 1 - column : column)];
        if (colour) {
          context.fillStyle = colour;
          context.fillRect(x + column * scale, y + row * scale, scale, scale);
        }
      }
    }
  }

  root.Office = root.Office || {};
  root.Office.sprites = { frames: frames, width: WIDTH, height: HEIGHT, paletteFor: paletteFor, draw: draw };
})(window);

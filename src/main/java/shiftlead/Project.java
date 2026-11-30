package shiftlead;

/** @param boardUrl the Projects board whose columns are this project's issue states, or null */
record Project(long id, String name, String boardUrl) {}

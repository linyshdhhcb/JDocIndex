"""Run the demo with an additional container recreation and persistence check."""
from demo import main


if __name__ == "__main__":
    main(verify_restart=True)

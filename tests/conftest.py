from __future__ import annotations

import pytest

from tests.harness import NotificationStack
from tests.stack import Stack


@pytest.fixture(scope="session")
def stack() -> Stack:
    live = Stack()
    live.start()
    yield live
    live.stop()


@pytest.fixture
def client(stack: Stack) -> NotificationStack:
    stack.reset()
    return stack.client


@pytest.fixture
def clean_stack(stack: Stack) -> Stack:
    stack.reset()
    return stack
